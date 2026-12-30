package com.vibetoon.desktop

import com.vibetoon.desktop.export.ExportFormat
import com.vibetoon.desktop.export.ExportResult
import com.vibetoon.desktop.export.FrameExporter
import com.vibetoon.desktop.theme.KdeColors
import com.vibetoon.nativebridge.LayerInfo
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Canvas
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.abs
import kotlin.math.roundToInt

// Ресайз окна дебаунсится: пока размер меняется чаще, чем раз в это окно, буферы не трогаем.
// Сама политика (когда пере-презентовать, когда пересчитывать) — в ResizeSmoothing.
/** Шаг поворота холста на один щелчок колеса (кнопка 3 / Shift). */
private const val ROTATION_STEP_DEGREES = 4f

private const val RESIZE_RETRY_MILLIS = 140

/** Immutable brush colour state handed to the native paint pipeline for each stroke. */
internal data class PaintStyle(val r: Float, val g: Float, val b: Float, val opacity: Float, val alphaLock: Boolean)

/** View transform mirrored between the native camera and the desktop input mapping. */
internal data class CameraState(
    val zoom: Float,
    val panX: Float,
    val panY: Float,
    val rotationDeg: Float,
    val flipX: Boolean,
    val flipY: Boolean,
)

/**
 * Прозрачный курсор холста: платформа не умеет «совсем без курсора», поэтому над холстом
 * ставится полностью прозрачная картинка, а видимый прицел рисует рендерер.
 * Объявлен на верхнем уровне, потому что init-блок класса обращается к нему раньше,
 * чем инициализировались бы поля экземпляра, объявленные ниже по тексту.
 */
/**
 * Масштаб системы для курсоров инструментов (sprint 26).
 *
 * Объявлен на верхнем уровне по той же причине, что и [hiddenAwtCursor]: `refreshCanvasCursor()`
 * вызывается из init-блока раньше, чем инициализировались бы поля экземпляра.
 */
private val toolCursorDpiScale: Float by lazy { ToolCursorPolicy.dpiScale() }

private val hiddenAwtCursor: java.awt.Cursor by lazy {
    runCatching {
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        toolkit.createCustomCursor(image, java.awt.Point(0, 0), "vibetoon-hidden-cursor")
    }.getOrElse {
        java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR)
    }
}

/** D3D11-устройство принадлежит одному рабочему потоку; планирование и отрисовка — на EDT. */
class RendererPreview(
    private val triangle: Boolean = false,
    initialPsdPath: String? = null,
    private val layerIndex: Int? = null,
    private val enableStarterCanvas: Boolean = false,
) : JPanel() {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "vibetoon-render").apply { isDaemon = true } }
    private val closedLatch = CountDownLatch(1)
    private var closed = false // EDT only
    private var busy = false
    private var dirty = false
    @Volatile private var failed = false
    private var playing = true
    @Volatile private var timelinePlaybackActive = false
    // Курсор кисти: три волатильных поля вместо Pair — на движении мыши это событие в кадре,
    // а во время мазка ещё и по событию на каждый сэмпл.
    @Volatile private var cursorX = 0
    @Volatile private var cursorY = 0
    @Volatile private var cursorVisible = false
    @Volatile var activePsdPath: String? = initialPsdPath
        private set
    /** Короткая сводка последнего открытия: сколько слоёв декодировано (для статус-строки). */
    @Volatile var lastOpenSummary: String? = null

    /** Путь последнего сохранённого/открытого проекта `.vtproj` (для «Сохранить» без диалога). */
    @Volatile var activeProjectPath: String? = null
        private set
    private var tool = StrokeTool.BRUSH // EDT only
    private var studioTool = StudioTool.BRUSH // EDT only: pick/pan/zoom never open a stroke
    @Volatile private var paintStyle = PaintStyle(0.10f, 0.10f, 0.12f, 1f, false)
    @Volatile private var brushRadius = 5f
    private val stabilizer = StrokeStabilizer() // EDT only
    @Volatile private var stabilizerEnabled = false
    @Volatile private var stabilizerStrength = 0.65f
    // Интерполяция Soft/Strong/Off и Taper живут на EDT рядом со стабилизатором:
    // точки уже сглажены и сужены до того, как попадут в очередь рендера.
    private val strokeEngine = StrokeEngine() // EDT only

    /** Жёсткость края оттиска из пресета кисти; уходит в нативный хост на начале штриха. */
    private var brushHardness = 0.6f

    /**
     * Параметры смоука. Перенос пигмента считается в нативной части по CPU-копии слоя,
     * поэтому в горячем пути рисования нет ни одного чтения слоя с GPU (`readback=0`).
     */
    @Volatile private var smudgeSettings = SmudgeSettings()
    @Volatile private var cameraZoom = 1f
    @Volatile private var cameraPanX = 0f
    @Volatile private var cameraPanY = 0f
    @Volatile private var cameraRotationDeg = 0f
    @Volatile private var cameraFlipX = false
    @Volatile private var cameraFlipY = false
    @Volatile private var cameraDirty = false
    private var panAnchor: Pair<Int, Int>? = null
    /** Space удерживается над холстом: ЛКМ временно панорамирует, как в Krita. */
    private var spaceHeld = false
    /** Режим окна: кадр презентуется swap chain'ом, AWT пиксели холста не рисует. */
    @Volatile private var presentMode = false
    /** HWND тяжелого AWT-Canvas, снятый с EDT через JAWT. */
    @Volatile private var presentHwnd = 0L
    /** Аварийный выключатель режима окна: одного отказа достаточно, чтобы вернуться на AWT. */
    /** Пользовательский запрет present-пути (`-Dvibetoon.present=false`) — только он постоянный. */
    private val presentAllowed = System.getProperty("vibetoon.present", "true") != "false"

    @Volatile private var gpuOverlayAvailable = true
    @Volatile private var presentSwapsEnabled = presentAllowed

    /** Когда снова пробовать привязать окно после сбоя present-пути (nanoTime). */
    @Volatile private var presentRetryAt = 0L
    @Volatile private var presentRetryDelayMs = 2_000L

    /** Окно подсчёта кадров/с для лога: «2 fps» из отчёта должно быть видно в логе. */
    private var fpsWindowStartNanos = 0L
    private var fpsWindowFrames = 0

    /**
     * Статистика последнего кадра от нативного рендерера (слои, отсечение, регион, калька).
     * Читается рабочим потоком не чаще раза в секунду и попадает в строку «кадры/с»:
     * без неё «1,9 кадр/с» на холсте 4800x7000 нельзя разложить на причину — полная
     * пересборка 79 слоёв, калька или readback.
     */
    @Volatile private var lastFrameStats = ""
    private var lastFrameStatsNanos = 0L // worker only
    private var panStartX = 0f
    private var panStartY = 0f
    internal var onColorPicked: ((Int) -> Unit)? = null // EDT only
    internal var onCameraChanged: ((CameraState) -> Unit)? = null // EDT only
    private var operationLocked = false // EDT: metadata/export must not race with input
    @Volatile private var operationEpoch = 0L // native callback producer may be off-EDT
    @Volatile private var mouseDown = false // one active mouse, touch, or pen stroke (EDT)
    private var activeId = 0
    private var activeKind = PointerKind.MOUSE
    private var lastPressure = 1f
    private var lastTiltX = 0f
    private var lastTiltY = 0f
    private var pointerAdapter = 0L
    private val pointerCallbacks = AtomicInteger()
    private val pointerOverflow = AtomicBoolean()
    /** Сколько событий пера коалесцировано из-за переполнения очереди (штрих не отменяется). */
    private val pointerCoalesced = AtomicInteger()
    private var pointerCoalescedLogged = 0
    @Volatile internal var pointerStatusCount = 0
        private set
    @Volatile internal var pointerInstalled = false
        private set
    private val canvas = object : Canvas() {
        override fun paint(g: Graphics) { paintPreview(g) }
        override fun update(g: Graphics) = paint(g)
    }.apply {
        // AWT красит «ничей» фон компонента своим светлым дефолтом: при растягивании окна
        // правый/нижний край успевал мигнуть белым до кадра D3D. Подложка — цвет темы,
        // тот же, что у нативного WM_ERASEBKGND.
        background = StudioWindowTheme.awtCanvasErase()
    }
    private var historyBusy = false // EDT: excludes strokes and layer changes while restoring
    private var session: EditableSessionModel? = null // render worker only
    private var originalPsdBaseline: List<LayerInfo> = emptyList() // render worker only
    private val uploadedLayerGenerations = linkedMapOf<Int, Long>() // render worker only
    private val uploadedCelBuffers = HashMap<Int, ByteArray>() // Identity; render worker only
    private var layerUploadBuffer: ByteBuffer? = null // Reused by synchronous JNI uploads
    private var playbackTickPending = false // EDT only
    private var pendingScrubIndex: Int? = null // EDT: coalesces drag seeks while one async frame upload is in flight
    @Volatile private var activeCanvasWidth = EditableSessionModel.STARTER_WIDTH
    @Volatile private var activeCanvasHeight = EditableSessionModel.STARTER_HEIGHT
    @Volatile private var activeLayerOffsetX = 0
    @Volatile private var activeLayerOffsetY = 0
    @Volatile private var activeLayerIsVisible = true
    @Volatile internal var isolateSelectedLayer = false // scene view only; worker writes
        private set
    @Volatile internal var compositeSession = false
        private set
    @Volatile private var fxStack: List<FxLayerSpec> = emptyList()
    @Volatile private var symbols: List<SymbolSpec> = emptyList()
    private val fxActive: Boolean get() = fxStack.any { it.enabled && it.opacity > 0f }
    @Volatile internal var latestTimelineSnapshot: EditableSessionModel.TimelineSnapshot? = null
    /** Onion skin is a display overlay only; it never changes layer pixels or exported frames. */
    @Volatile internal var onionSettings = OnionSkinSettings()
        private set
    internal val onionSkinEnabled: Boolean get() = onionSettings.enabled
    private val onionRevision = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var onionBuiltRevision = -1
    private data class OnionSlotImage(val offset: Int, val image: BufferedImage)
    /** Сколько слотов кальки сейчас загружено: пиксели живут только до загрузки в GPU. */
    private data class OnionImages(val count: Int = 0)
    private var onionImages = OnionImages() // render worker cache
    private var paintedOnionImages = OnionImages() // EDT; published with matching frame

    /** Качество рендера во время Play: Auto/100 %, 75 % или 50 % (на паузе всегда 100 %). */
    @Volatile internal var playResolution = PlayResolution.AUTO
        private set
    // Кэш композитных кадров воспроизведения: только рабочий поток рендера.
    private val playFrameCache = PlaybackFrameCache<BufferedImage>(bytesOf = { it.width.toLong() * it.height * 4L })
    private var contentRevision = 0L
    @Volatile private var passThroughIds: Set<Int> = emptySet()
        private set

    @Volatile private var finishingStroke = false
    /** Штрих закончен, но снимок области для Undo ещё едет с GPU (не блокируем ни EDT, ни кадр). */
    @Volatile private var pendingPatchWaiting = false
    /** Опрос отложенного снимка области штриха (EDT, не чаще [PATCH_POLL_MILLIS] мс). */
    private var patchPollTimer: javax.swing.Timer? = null
    private var pendingPatchStartedNanos = 0L
    private var pendingPatchLayerId = -1
    private var pendingPatchGeneration = 0L
    private var pendingPatchWidth = 1
    private var pendingPatchHeight = 1
    /** Последнее известное число штрихов без шага Undo (патч больше бюджета истории). */
    private var lastHistorySkipped = 0L
    /** Диагностика штриха: сколько сэмплов дошло до натива и сколько заняло завершение. */
    private var strokeSampleCount = 0
    private var strokeBatchCount = 0
    private var strokeStartNanos = 0L
    private var strokeQueueNanos = 0L
    private var strokeQueueMaxNanos = 0L
    private var strokeRasterNanos = 0L
    private val patchPollQueued = AtomicBoolean()
    /** Самый долгий штрих с прошлого кадра (мс) — виден в статистике кадра. */
    @Volatile private var lastStrokeMillis = 0L
    @Volatile private var lastStrokePatchMillis = 0L
    /** Диагностика: сколько штрихов прочитали слой с GPU (критерий приёмки — ноль). */
    @Volatile private var strokeReadbackViolations = 0
    @Volatile private var lastStrokeReadbackCount = 0L
    private var strokeTool = StrokeTool.BRUSH
    private var lastPointX = 0f
    private var lastPointY = 0f
    // Горячий путь ввода: координаты события пишутся в поля, чтобы не создавать Pair
    // (с упаковкой двух Float) на каждый сэмпл стилуса.
    private var pendingPointX = 0f
    private var pendingPointY = 0f
    // Ввод копится в кольцевом буфере фиксированного размера: одна задача воркера и
    // один нативный батч на пачку сэмплов вместо задачи и invokeLater на каждый сэмпл.
    // Ввод идёт через production-пайплайн: переполнение коалесируется, штрих не отменяется.
    private val inputPipeline = StrokeInputPipeline()
    private val inputQueue: StrokeSampleQueue get() = inputPipeline.queue
    private val inputSample = FloatArray(StrokeSampleQueue.WIDTH)
    private val moveBatch = StrokeBatchBuffer()
    private val moveBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(StrokeBatchBuffer.DEFAULT_CAPACITY * StrokeBatchBuffer.STRIDE * 4)
        .order(java.nio.ByteOrder.nativeOrder())
    private val moveFloats: java.nio.FloatBuffer = moveBuffer.asFloatBuffer()
    /**
     * Семантика «сколько ввода ещё не доехало до нативного штриха»: сэмплы в очереди плюс
     * задачи дренажа в полёте. Раньше это был отдельный флаг drainScheduled, теперь его
     * ведёт пайплайн (лимит 1–2 задачи), и здесь остаётся только сумма для диагностики.
     */
    private val inputBacklog: Int get() = inputQueue.size + inputPipeline.inFlightDrains

    private companion object {
        /** Предел ширины копии кадра/слоя для AWT-слоя в режиме правки (спринт 32.1). */
        internal const val EDIT_BASE_MAX_WIDTH = 1600

        /** Предел ширины копии пикселей слоя для оверлея деформации. */
        internal const val DEFORM_SOURCE_MAX_WIDTH = 1600

        /**
         * Спринт 32.2: порог обновления курсора при наведении в режиме правки (~40 Гц).
         *
         * Наведение идёт с частотой опроса мыши (до 240 Гц), а на каждый вызов строится сцена
         * правки и делается hit-test цели. Курсор не виден чаще 40 Гц, поэтому остальные события
         * только обновляют позицию пера.
         */
        internal const val HOVER_CURSOR_MIN_NANOS = 24_000_000L

        // Ёмкость очереди ввода задаётся StrokeSampleQueue: штрих не отменяется на пороге.
        /** Фаза «перо в воздухе»: пришла позиция, штриха нет. */
        const val HOVER_PHASE = 4
        /** Сколько кадров подряд можно «лечить» повтором, прежде чем честно остановить превью. */
        const val MAX_FRAME_SOFT_RETRIES = 3
        /** Период опроса отложенного снимка области штриха: 16 мс ≈ один кадр. */
        const val PATCH_POLL_MILLIS = 16
        /** Сколько раз пытаемся вернуть прямой вывод на окно, прежде чем остаться на CPU-кадре. */
        const val MAX_PRESENT_RETRY_ATTEMPTS = 8
    }
    /** Один владелец D3D-хоста — рендер-поток; счётчик нарушений живёт здесь. */
    private val renderThreadGuard = RenderThreadAccessGuard()
    private var workerStrokeFailed = false // worker only
    @Volatile private var workerTerminalFailure = false // worker mostly; сбрасывается кнопкой «перезапустить превью»
    private var failRecoveryForSmoke = false // worker only; deterministic process smoke
    @Volatile private var recoveryEpoch = 0
    @Volatile private var recovering = false
    @Volatile internal var recoveryCount = 0
        private set
    private val layerState = DesktopLayerState() // worker only; no native resources
    internal var onLayersChanged: ((LayerPanelState) -> Unit)? = null // EDT only
    internal var onStrokeHistoryChanged: ((Boolean, Boolean) -> Unit)? = null // EDT only
    internal var onTimelineChanged: ((EditableSessionModel.TimelineSnapshot?) -> Unit)? = null // EDT only
    @Volatile internal var latestLayerPanel = LayerPanelState()
        private set
    private var host = 0L // worker only
    @Volatile private var hostWidth = 0
    // Дебаунс ресайза: пока пользователь тянет край окна, размер меняется каждый кадр.
    // ResizeBuffers и переаллокация текстур в этом шторме дают лаги и падения в d3d11.
    private var lastCompWidth = 0
    private var lastCompHeight = 0
    private var lastSizeChangeNanos = 0L
    private var resizeRetry: javax.swing.Timer? = null
    private val nativeSizePosted = AtomicBoolean()
    private val resizePulse = Timer(16) {
        if (!closed && !failed && !startScreenCovered) {
            cancelMouseStroke()
            noteWindowInteraction(180)
            // ResizeSmoothing сам выбирает один Present или полноценный кадр.
            invalidateFrame()
        }
    }.apply { isRepeats = false }

    private fun queueViewportResize() {
        if (!startScreenCovered && !closed && !resizePulse.isRunning) resizePulse.start()
    }
    @Volatile private var hostHeight = 0
    private val awtFrames = AwtFrameBuffer()
    private var frame: BufferedImage? = null
    private var message = "Starting Direct3D 11..."
    private val samples = ArrayDeque<Double>()
    @Volatile internal var frameSignature = 0L
        private set
    @Volatile var framesCompleted = 0
    /**
     * Диагностика последнего кадра, снятая на рабочем потоке (там же, где живёт хост):
     *  * [lastStrokePrepMicros] — сколько заняла подготовка «before» в последнем нажатии пера;
     *  * [gpuWarmupMicros] — фоновый прогрев шейдеров/состояний (0 — не выполнялся);
     *  * [layerReadbackCount] — чтения слоя целиком с GPU (на штрихе расти не должны);
     *  * [onionOverlayFrames] — кадры, где калька пересобралась дешёвым выводом;
     *  * [onionFullRepaints] — кадры, где калька совпала с полной перерисовкой холста;
     *  * [fullRedraws] — полные перерисовки холста (критерий «калька не стоит целого кадра»).
     */
    @Volatile var lastStrokePrepMicros: Long = 0L
        private set
    @Volatile var gpuWarmupMicros: Long = 0L
        private set
    @Volatile var layerReadbackCount: Long = 0L
        private set
    @Volatile var onionLayerCount: Int = 0
        private set
    @Volatile var onionOverlayFrames: Long = 0L

    /**
     * Сколько раз перерисовывалась накладка кальки (`калька-обновл=`).
     *
     * Sprint 27: критерий приёмки «калька выключена — проходов нет» проверяется по этому
     * счётчику: он обязан остаться нулевым, как и [onionOverlayFrames].
     */
    @Volatile var onionOverlayUpdates: Long = 0L
        private set
    @Volatile var onionFullRepaints: Long = 0L
        private set
    @Volatile var fullRedraws: Long = 0L
        private set
    @Volatile var partialRedraws: Long = 0L
        private set

    /** Рабочий поток: обновить счётчики диагностики (дешёвые геттеры нативного хоста). */
    private fun refreshHostCounters() {
        if (host == 0L) return
        lastStrokePrepMicros = runCatching { NativeSmoke.strokePrepMicros(host) }.getOrDefault(lastStrokePrepMicros)
        gpuWarmupMicros = runCatching { NativeSmoke.warmupMicros(host) }.getOrDefault(gpuWarmupMicros)
        layerReadbackCount = runCatching { NativeSmoke.layerReadbacks(host) }.getOrDefault(layerReadbackCount)
        val stats = runCatching { NativeSmoke.renderStats(host) }.getOrNull() ?: return
        RenderStatsTokens.long(stats, "калька")?.let { onionLayerCount = it.toInt() }
        RenderStatsTokens.long(stats, "калька-вывод")?.let { onionOverlayFrames = it }
        RenderStatsTokens.long(stats, "калька-обновл")?.let { onionOverlayUpdates = it }
        RenderStatsTokens.long(stats, "калька-полных")?.let { onionFullRepaints = it }
        RenderStatsTokens.long(stats, "полных")?.let { fullRedraws = it }
        RenderStatsTokens.long(stats, "по области")?.let { partialRedraws = it }
    }
    /**
     * Стартовый экран закрывает холст: кадры не рисуются и не презентуются.
     *
     * В открытом проекте во время перетаскивания окна Compose-слой не перерисовывается, а
     * холст живёт на своём нативном Present — поэтому окно не замирает. На стартовом экране
     * кадры шли в фоне под заставкой и конкурировали с окном за GPU: `SkiaLayer.paint` →
     * `Direct3DContextHandler.flush` на EDT стоял до 1.5 c. Здесь тот же контур, что в
     * открытом проекте: пока холст не виден, GPU не работает вовсе.
     */
    @Volatile private var startScreenCovered = false
    /** Нативный хост создан: документ можно открывать, не дожидаясь первого кадра. */
    @Volatile var hostReady = false
    /** Текущая длинная задача рабочего потока: по ней сторож пишет, где именно зависло. */
    @Volatile private var taskName = ""
    @Volatile private var taskStartedAt = 0L
        private set
    @Volatile var lastError: String? = null
    /** Причина, по которой последний запрос на открытие документа не приняли. */
    @Volatile var openDocumentRejection: String? = null
        private set
    private val windowColors = KdeColors.loadResource()
    private fun awtColor(key: String): Color = windowColors.rgb("Colors:Window", key).let { Color(it.red, it.green, it.blue) }
    private val editComposeRetry = Timer(0) {
        if (editTool != null && editComposeRequested) requestFrame()
    }.apply { isRepeats = false }
    private val timer = Timer(16) { invalidateFrame() }.apply { isRepeats = false }

    /**
     * Пока пользователь тянет рамку окна или тащит окно по экрану, Windows крутит свой
     * модальный цикл и D3D-ресайз в этот момент даёт рывки. Мы не трогаем ресурсы, пока
     * размер/позиция не устоятся: кадр откладывается, а не выполняется «в борьбе».
     */
    @Volatile private var interactionUntilNanos = 0L
    @Volatile private var interactionStartNanos = 0L
    @Volatile private var lastInteractionNanos = 0L

    internal fun noteWindowInteraction(millis: Int = 200) {
        val now = System.nanoTime()
        // Новый «жест» начинается после паузы: иначе один длинный драг копил бы паузу вечно.
        if (now - lastInteractionNanos > 300_000_000L) {
            interactionStartNanos = now
            interactivePresentBroken = false   // новый жест — пробуем быстрый путь снова
        }
        lastInteractionNanos = now
        // Жёсткий потолок на всю серию событий: кадр обязан появиться максимум через 1.2 с,
        // даже если Windows сыплет resize/move без остановки.
        val deadline = interactionStartNanos + 1_200_000_000L
        interactionUntilNanos = minOf(now + millis * 1_000_000L, deadline)
        if (!SwingUtilities.isEventDispatchThread()) return
        if (dirty) scheduleResizeRetry()
    }

    /** Сообщение о том, почему действие кадра не выполнено (показывается в статусной строке). */
    internal var onActionRejected: ((String) -> Unit)? = null

    /** Хост пирог-меню: холст только сообщает координаты, окно меню живёт на стороне UI. */
    internal interface PieMenuHost {
        fun pieShow(screenX: Int, screenY: Int)
        fun pieMove(screenX: Int, screenY: Int)
        fun pieCommit(screenX: Int, screenY: Int)
        fun pieCancel()
    }

    internal var pieMenuHost: PieMenuHost? = null

    /**
     * Клик по холсту (sprint 25): UI-слой сбрасывает по нему «ввод текста».
     *
     * Первопричина: флаг `TextFieldFocusTracker.editing` мог «залипнуть» (поле исчезло из
     * композиции, не прислав `onFocusChanged(false)`), и тогда Space не переключал
     * воспроизведение до конца сессии. Клик по холсту — однозначный признак, что ввод
     * закончен: он приходит на EDT и стоит один раз на нажатие.
     */
    internal var onCanvasPressed: (() -> Unit)? = null // EDT only
    private var pieTracking = false

    // --- Sprint 28: прямое взаимодействие с рамкой и сеткой на холсте (только EDT) ---
    //
    // Раньше рамку и сетку можно было менять только панелью дока. Здесь — hit-test и жест по
    // самому холсту. Прокси и рамка выводятся поверх кэшированного кадра без
    // чтения слоя и пересчёта сцены на каждое движение мыши.
    @Volatile internal var editTool: EditTool? = null
        private set
    /** Сцена правки на текущем кадре: выделение, состояние рамки, сетка, ключи. */
    internal var editSceneProvider: (() -> EditScene?)? = null
    /** Коммит жеста: единственный путь записи ключей `TRANSFORM`/`MESH`/`WARP`. */
    internal var onEditCommit: ((EditStep) -> EditableSessionModel.KeyChange)? = null
    /** Выделение изменилось (прямоугольник/лассо по холсту). */
    internal var onSelectionChanged: ((Selection) -> Unit)? = null

    /**
     * Спринт 29-fix: сброс инструмента правки по инициативе превью (новый проект/открытие файла).
     *
     * Состояние инструмента живёт в Compose (`editTool`), поэтому превью не может выключить его
     * молча: оно сообщает UI, и тот делает полный сброс (инструмент, выделение, ключи).
     */
    internal var onEditToolReset: (() -> Unit)? = null

    internal var onEditRestored: ((EditableSessionModel.EditKeys) -> Unit)? = null

    internal fun recordKeyChange(keys: EditableSessionModel.KeyChange) {
        submitDeform("ключи сетки") {
            session?.recordDeformation(keys)
            publishStrokeAvailability()
        }
    }

    /** Когда последний раз считали базовый кадр — для троттлинга CPU-пути в режиме правки. */
    @Volatile private var lastComposeAtMs = 0L

    // --- Спринт 30: деформация пикселей активного слоя -------------------------------------
    /** Пиксели активного слоя, снятые один раз при входе в инструмент (источник для превью). */
    @Volatile private var deformSource: BufferedImage? = null
    /**
     * Уменьшенная копия пикселей слоя для AWT-слоя (спринт 32.1).
     *
     * `paintDeformLayerFallback` кладёт слой по его рамке на каждую перерисовку; на 4K-слое
     * масштабирование исходного буфера в Java2D — это десятки миллисекунд на кадр, и мышь
     * с частотой ~120 Гц держала EDT полностью занятым («полное зависание» при активном
     * Transform/Mesh/Warp). Копия считается один раз на рабочем потоке.
     */
    @Volatile private var deformSourcePreview: BufferedImage? = null
    /**
     * Уменьшенная копия базового кадра для режима правки (см. [paintPreview]).
     *
     * Пока инструмент активен, present выключен и кадр рисует AWT. Масштабирование
     * полноразмерного кадра (4K → окно) на каждую перерисовку было тем же узким местом.
     */
    @Volatile private var editBaseImage: BufferedImage? = null
    /**
     * Спринт 32.2: счётчики «что держит EDT» для инструментов правки.
     *
     * EDT-рисование оверлея (базовый кадр + рамка/сетка) и стоимость переключения инструмента
     * пишутся в журнал раз в ~5 c: по ним видно, цена кадра — блит или масштабирование,
     * а не гадать по «лагает».
     */
    private var overlayPaintNanos = 0L
    private var overlayPaintCount = 0L
    private var overlayPaintMaxNanos = 0L
    /** Снимок счётчиков на начало жеста: дельта readback/композитов на один жест. */
    private var gestureStartedAtNanos = 0L
    private var gesturePaints = 0
    private var gesturePaintNanos = 0L
    private var gestureQueueNanos = 0L
    private var gesturePresentNanos = 0L
    private var gestureRasterNanos = 0L
    // Снимки статистики снимает тот же worker, который выполняет запекание.
    private var gestureReadbacksAtStart = 0L
    private var gestureLayersAtStart = 0L

    private fun frameReadbacks(): Long =
        RenderStatsTokens.long(NativeSmoke.renderStats(host), "readback") ?: 0L

    private var gestureComposesAtStart = 0L
    /** Сколько раз пересобирался композит (диагностика двойного пересчёта на выходе). */
    private var composeCount = 0L
    /** Время последнего обновления курсора при наведении в режиме правки (см. порог выше). */
    private var lastHoverCursorNanos = 0L
    /** Кадр, с которого снят [deformSource]: смена кадра обязана переснять источник. */
    private var deformSourceFrame = -1
    /** Готовое превью деформации: маленький буфер, рисуется поверх базового кадра. */
    private var deformPreviewImage: LayerDeform.PlacedPreview? = null
    @Volatile private var deformLayerId = -1
    @Volatile private var deformLayerWidth = 0
    @Volatile private var deformLayerHeight = 0
    /** Последняя длительность отрисовки оверлея/деформации — уходит в строку «кадр/с». */
    @Volatile private var lastOverlayMillis = 0f
    @Volatile private var lastDeformMillis = 0f
    /**
     * Состояние ключа на начало жеста: печём **дельту** `next ∘ prev⁻¹`, иначе повторный жест
     * применялся к уже сдвинутым пикселям и картинка уезжала вдвое (ключ 20 px → слой 30 px).
     */
    private var deformPrevTransform = TransformState.IDENTITY
    private var deformPrevGrid: DeformGrid? = null
    /** Опорная точка на начало жеста: превью и запекание берут её из одного места. */
    private var deformPrevPivot: ImagePoint? = null
    private var gestureFrame: LayerDeform.CanvasFrame? = null
    /** Рамка слоя в холсте: деформация считается в координатах холста, а не центра слоя. */
    @Volatile private var deformLayerOffsetX = 0
    @Volatile private var deformLayerOffsetY = 0
    @Volatile private var deformCanvasWidth = 0
    @Volatile private var deformCanvasHeight = 0
    /**
     * Прямой буфер для `replaceLayerChecked`.
     *
     * JNI читает адрес через `GetDirectBufferAddress`, а он **есть только у direct-буфера**.
     * `ByteBuffer.wrap(ByteArray)` — буфер в куче Java: адрес `null`, натив отвечает
     * «invalid replacement buffer» и `-99`. Именно поэтому `Transform`/`Mesh`/`Warp` не меняли
     * пиксели вообще: ключ писался, а замена слоя молча отклонялась.
     */
    private var deformReplaceBuffer: ByteBuffer? = null
    /** Слой, скрытый из композита на время правки: его пиксели рисует AWT-оверлей. */
    @Volatile private var deformHiddenLayerId = -1
    /** Запеканий/откатов в очереди: `Ctrl+Z` ждёт их, иначе отменит ключ без пикселей. */
    private val deformPending = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Спринт 29-fix: в режиме правки полный кадр считается **по требованию**.
     *
     * Раньше кадр пересчитывался на каждом тике таймера и каждом движении мыши: полная
     * композиция с readback стоит сотни миллисекунд, отсюда 2.6 кадра/с и «фриз» холста при
     * `Mesh`/`Warp`. Теперь оверлей (рамка, сетка, ручки) живёт на AWT-слое поверх готового
     * кадра и двигается с частотой отрисовки, а кадр пересчитывается только когда меняется
     * документ: смена инструмента, коммит жеста, undo, смена кадра/слоя, ресайз.
     */
    @Volatile private var editComposeRequested = false
    private val editGesture = EditGesture()
    private val nodeSamples = DeformDragSamples()
    private val nodeTimer = javax.swing.Timer(16) {
        nodeSamples.drain { x, y -> renderEditDrag(x, y, false, preview = true) }
    }.apply { isRepeats = false }
    private var editDragging = false
    private var editPointerId: Int? = null
    private var selectionDraft: SelectionDraft? = null
    private var editLiveTransform = TransformState.IDENTITY
    private var editLiveGrid: DeformGrid? = null
    private var editHoverTarget = EditTarget.NONE

    val currentDocumentId: String?
        get() = activePsdPath ?: if ((enableStarterCanvas || latestTimelineSnapshot != null) && !triangle) EditableSessionModel.STARTER_DOCUMENT_ID else null

    val isInteractiveSession: Boolean
        get() = !triangle && (activePsdPath != null || enableStarterCanvas || latestTimelineSnapshot != null)

    init {
        // Сторож: рабочий поток однопоточный, поэтому зависание внутри нативного вызова
        // выглядит как «навсегда инициализируется». Пишем это в лог с именем задачи.
        Thread({
            var lastReport = 0L
            while (!closed) {
                try {
                    Thread.sleep(1000)
                } catch (interrupted: InterruptedException) {
                    return@Thread
                }
                val started = taskStartedAt
                if (started == 0L || !busy) continue
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                if (elapsedMs < 5_000) continue
                val now = System.nanoTime()
                if (now - lastReport < 10_000_000_000L) continue
                lastReport = now
                VtLog.w("render", "задача «$taskName» идёт $elapsedMs ms — вероятно зависание в нативном коде")
            }
        }, "vibetoon-watchdog").apply { isDaemon = true }.start()

        // Neutral graphite behind the rendered frame so the canvas never shows a tinted window.
        background = Color(0x23, 0x23, 0x23)
        layout = BorderLayout()
        canvas.background = background
        add(canvas, BorderLayout.CENTER)
        // Только размер самого Canvas влияет на буферы. Перенос окна не меняет сцену.
        canvas.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = queueViewportResize()
            override fun componentShown(e: ComponentEvent) {
                if (!startScreenCovered) invalidateFrame()
            }
        })
        addPropertyChangeListener("graphicsConfiguration") { queueViewportResize() }
        canvas.isFocusable = true
        // Курсор скрыт с первого кадра: виден только контурный прицел.
        refreshCanvasCursor()
        // Резервный (последний) путь отмены прямо на компоненте холста — паттерн «одна
        // команда, несколько входов» из Godot InputMap / ImGui routing: если глобальные
        // AWT-диспетчеры клавиш событие не увидели (фокус уехал, событие забрал тяжёлый
        // компонент), отмену всё равно получит сама модель. Двойного срабатывания нет:
        // когда диспетчер обработал клавишу, событие до компонента не доходит.
        canvas.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (!e.isControlDown || e.isAltDown) return
                val code = e.keyCode
                val isUndo = code == java.awt.event.KeyEvent.VK_Z && !e.isShiftDown
                val isRedo = (code == java.awt.event.KeyEvent.VK_Z && e.isShiftDown) ||
                    code == java.awt.event.KeyEvent.VK_Y
                if (!isUndo && !isRedo) return
                VtLog.i("keys", "${if (isRedo) "redo" else "undo"}: клавиша пришла прямо на холст")
                undoSmart(isRedo)
                e.consume()
            }
        })
        val mouse = object : MouseAdapter() {
            /** Начало панорамирования: средняя кнопка, Space+ЛКМ и инструмент «рука». */
            private fun beginPan(x: Int, y: Int) {
                panAnchor = x to y
                panStartX = cameraPanX
                panStartY = cameraPanY
                canvas.cursor = hiddenAwtCursor
            }

            override fun mousePressed(e: MouseEvent) {
                onCanvasPressed?.invoke()
                cursorX = e.x; cursorY = e.y; cursorVisible = true
                // Правая кнопка — круговое меню инструментов/кистей и поворот холста.
                if (e.button == MouseEvent.BUTTON3 && !closed && isInteractiveSession && !timelinePlaybackActive &&
                    !mouseDown && !finishingStroke && !historyBusy) {
                    val host = pieMenuHost
                    if (host != null) {
                        pieTracking = true
                        host.pieShow(e.xOnScreen, e.yOnScreen)
                        return
                    }
                }
                if (closed || failed || recovering || operationLocked || !isInteractiveSession ||
                    timelinePlaybackActive || mouseDown || finishingStroke || historyBusy || latestLayerPanel.selecting) return
                // Панорама как в Krita: средняя кнопка мыши или Space + ЛКМ. Содержимое слоёв
                // не меняется — двигается только камера вьюпорта.
                if (e.button == MouseEvent.BUTTON2 || (e.button == MouseEvent.BUTTON1 && spaceHeld)) {
                    beginPan(e.x, e.y)
                    return
                }
                if (e.button != MouseEvent.BUTTON1) return
                // Sprint 28: инструмент правки забирает ЛКМ себе — рамка и узлы сетки тянутся
                // прямо по холсту, а штрих в это время не начинается.
                if (editTool != null && beginEditGesture(e)) return
                when (studioTool) {
                    StudioTool.EYEDROPPER -> { pickColorAt(e.x, e.y); return }
                    StudioTool.ZOOM -> {
                        zoomAround(e.x, e.y, if (e.isAltDown || e.isShiftDown) 1f / 1.25f else 1.25f)
                        return
                    }
                    StudioTool.HAND -> { beginPan(e.x, e.y); return }
                    else -> Unit
                }
                if (!activeLayerIsVisible) return
                if (!readPointForMouse(e)) return
                val layer = inputPreviewLayer(latestLayerPanel) ?: return
                val pointX = pendingPointX
                val pointY = pendingPointY
                if (pointX < 0f || pointY < 0f || pointX >= layer.width || pointY >= layer.height) return
                canvas.requestFocusInWindow()
                mouseDown = true; activeId = 0; activeKind = PointerKind.MOUSE; strokeTool = tool
                lastPointX = pointX; lastPointY = pointY
                lastPressure = 1f; lastTiltX = 0f; lastTiltY = 0f
                queueInput(PenPhase.DOWN, pointX, pointY)
            }
            override fun mouseMoved(e: MouseEvent) {
                cursorX = e.x; cursorY = e.y; cursorVisible = true
                if (editTool != null) {
                    // Наведение: сцена + hit-test строятся не чаще порога (см. HOVER_CURSOR_MIN_NANOS).
                    val now = System.nanoTime()
                    if (now - lastHoverCursorNanos >= HOVER_CURSOR_MIN_NANOS) {
                        lastHoverCursorNanos = now
                        val previous = editHoverTarget
                        refreshEditCursor(e.x, e.y)
                        if (editHoverTarget != previous) requestEditOverlay()
                    }
                } else {
                    refreshCursorVisual()
                }
            }
            override fun mouseExited(e: MouseEvent) {
                cursorVisible = false
                if (editTool != null) {
                    editHoverTarget = EditTarget.NONE
                    requestEditOverlay()
                } else if (presentMode) {
                    pushCursorRing()
                    redrawCursorRing()
                } else {
                    canvas.repaint()
                }
            }
            override fun mouseDragged(e: MouseEvent) {
                cursorX = e.x; cursorY = e.y; cursorVisible = true
                if (pieTracking) {
                    pieMenuHost?.pieMove(e.xOnScreen, e.yOnScreen)
                    return
                }
                if (panAnchor != null) {
                    val anchor = panAnchor ?: return
                    val image = frame ?: return
                    val compW = canvas.width.takeIf { it > 0 } ?: width
                    val compH = canvas.height.takeIf { it > 0 } ?: height
                    if (compW <= 0 || compH <= 0) return
                    val dx = (e.x - anchor.first).toFloat() * image.width / compW
                    val dy = (e.y - anchor.second).toFloat() * image.height / compH
                    setPan(panStartX + dx, panStartY + dy)
                    return
                }
                if (continueEditGesture(e)) return
                if (presentMode) pushCursorRing()
                if (!mouseDown || activeKind != PointerKind.MOUSE) return
                if (!readPointForMouse(e)) return cancelMouseStroke()
                lastPointX = pendingPointX; lastPointY = pendingPointY
                // Переполнение очереди больше НЕ отменяет штрих: сэмпл коалесируется внутри
                // пайплайна (см. StrokeInputPipeline). Отмена рвала мазок на «точечки».
                queueInput(PenPhase.MOVE, pendingPointX, pendingPointY)
            }
            override fun mouseWheelMoved(e: MouseWheelEvent) {
                if (e.wheelRotation == 0 || closed || failed || recovering || !isInteractiveSession) return
                // Колесо с зажатой ПРАВОЙ кнопкой (или Shift) — поворот холста, как в Krita.
                // Раньше колесо умело только зум, и «поворот колесом на правую кнопку» не работал.
                val rightDown = pieTracking ||
                    (e.modifiersEx and MouseEvent.BUTTON3_DOWN_MASK) != 0 ||
                    (e.modifiersEx and MouseEvent.SHIFT_DOWN_MASK) != 0
                if (rightDown) {
                    e.consume()
                    rotateCameraBy(e.wheelRotation * ROTATION_STEP_DEGREES)
                    return
                }
                // Вверх по колесу (rotation < 0) приближает; шаг 15 % за щелчок.
                var factor = 1f
                val steps = abs(e.wheelRotation)
                repeat(steps) { factor *= if (e.wheelRotation < 0) 1.15f else 1f / 1.15f }
                zoomAround(e.x, e.y, factor)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON3 && pieTracking) {
                    pieTracking = false
                    pieMenuHost?.pieCommit(e.xOnScreen, e.yOnScreen)
                    return
                }
                if (pieTracking) return
                if (panAnchor != null) {
                    panAnchor = null
                    // Возвращаем курсор инструмента, а не системную стрелку: после панорамы
                    // кисть оставалась с обычным курсором и «пропадала» точка прицела.
                    refreshCanvasCursor()
                    return
                }
                if (finishEditGesture(e)) return
                if (!mouseDown || activeKind != PointerKind.MOUSE || e.button != MouseEvent.BUTTON1) return
                mouseDown = false; finishingStroke = true
                if (readPointForMouse(e)) {
                    lastPointX = pendingPointX; lastPointY = pendingPointY
                    queueInput(PenPhase.UP, pendingPointX, pendingPointY)
                } else {
                    queueInput(PenPhase.UP, lastPointX, lastPointY)
                }
            }
        }
        canvas.addMouseListener(mouse); canvas.addMouseMotionListener(mouse); canvas.addMouseWheelListener(mouse)
        canvas.addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) {
                // Потеря фокуса не должна оставлять «залипшую» панораму по Space.
                spaceHeld = false
                cancelMouseStroke()
            }
        })
    }

    /**
     * Space над холстом включает временную панораму и не уходит в глобальный шорткат
     * «Play/Pause». Вне холста Space работает как раньше.
     */
    private val spaceDispatcher = java.awt.KeyEventDispatcher { event -> handleSpaceKey(event) }

    private fun handleSpaceKey(event: KeyEvent): Boolean {
        // Space больше не «панорама над холстом»: он запускает/останавливает анимацию
        // (единое поведение с остальными шорткатами). Панорама — средняя кнопка мыши
        // или инструмент Hand.
        if (event.keyCode == KeyEvent.VK_SPACE && spaceHeld) {
            spaceHeld = false
            refreshCanvasCursor()
        }
        return false
    }

    private fun pointerOverCanvas(): Boolean = runCatching { canvas.mousePosition != null }.getOrDefault(false)

    override fun addNotify() {
        super.addNotify()
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(spaceDispatcher)
        // HWND снимается только с EDT и только у показанного компонента.
        SwingUtilities.invokeLater {
            if (!closed && presentHwnd == 0L) {
                presentHwnd = runCatching { NativeSmoke.hwndOfComponent(canvas) }.getOrDefault(0L)
            }
        }
        SwingUtilities.invokeLater {
            ensurePointerAdapterInstalled()
            if (!closed) { frameWatchdog.start(); strokeWatchdog.start() }
        }
    }

    private fun ensurePointerAdapterInstalled() {
        check(SwingUtilities.isEventDispatchThread())
        if (!closed && isDisplayable && pointerAdapter == 0L && isInteractiveSession) {
            try { pointerAdapter = NativeSmoke.installPointerAdapter(canvas, this) }
            catch (e: Exception) { e.printStackTrace(); pointerInstalled = false; message = "Windows pointer unavailable: ${e.message}"; canvas.repaint() }
        }
    }

    override fun removeNotify() {
        cancelMouseStroke()
        detachPointer()
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(spaceDispatcher)
        super.removeNotify()
    }

    private fun detachPointer() {
        check(SwingUtilities.isEventDispatchThread())
        if (pointerAdapter != 0L) { NativeSmoke.removePointerAdapter(pointerAdapter); pointerAdapter = 0L }
        pointerInstalled = false
    }

    /**
     * Спринт 33: кадр, который просили во время жеста окна.
     *
     * Пока идёт `WM_ENTERSIZEMOVE`, `requestFrame` копит только флаг: считать и презентовать
     * нечего — окно всё равно рисует система. На `WM_EXITSIZEMOVE` флаг сбрасывается и кадр
     * заказывается ровно один раз.
     */
    private var frameDeferredDuringWindowGesture = false

    /**
     * Сессия перемещения/ресайза окна из Win32 (`WM_ENTERSIZEMOVE` = 1, `WM_EXITSIZEMOVE` = 2,
     * `WM_SIZE` = 3). Пока Windows крутит модальный цикл, тяжёлый `ResizeBuffers` и полный кадр
     * откладываются, а готовый кадр пере-презентуется — холст не «замерзает» под рамкой.
     */
    fun onNativeWindowSession(kind: Int, width: Int, height: Int) {
        if (kind == 3 && (startScreenCovered || width <= 0 || height <= 0 ||
                !nativeSizePosted.compareAndSet(false, true))) return
        SwingUtilities.invokeLater {
            if (kind == 3) nativeSizePosted.set(false)
            if (closed || failed) return@invokeLater
            when (kind) {
                1 -> {
                    if (!startScreenCovered) noteWindowInteraction(400)
                    // Тот же признак нужен интерфейсу: пока жест идёт, окно не перерисовывается
                    // без нужды (на стартовом экране это Skia-Present на EDT).
                    WindowGestureState.begin(1)
                    VtLog.i("render", "окно: начался жест перемещения/ресайза")
                }
                2 -> {
                    WindowGestureState.end()
                    if (frameDeferredDuringWindowGesture) {
                        // Жест закончился: отложенный кадр заказывается один раз.
                        frameDeferredDuringWindowGesture = false
                        dirty = true
                        VtLog.i("render", "окно: жест закончился, отложенный кадр заказан")
                    }
                    if (startScreenCovered) return@invokeLater
                    val resized = resizePulse.isRunning || canvas.width != lastCompWidth || canvas.height != lastCompHeight
                    resizePulse.stop()
                    resizeRetry?.stop()
                    // Жест закончился: размер фиксируем сразу, полный кадр — следующим шагом.
                    lastSizeChangeNanos = System.nanoTime() - (ResizeSmoothing.SETTLE_MILLIS + 1) * 1_000_000L
                    interactionUntilNanos = 0L
                    interactivePresentBroken = false
                    if (resized || dirty) invalidateFrame()
                }
                4 -> {
                    val transform = (canvas.graphicsConfiguration ?: graphicsConfiguration)?.defaultTransform
                    val sx = transform?.scaleX ?: 1.0
                    val sy = transform?.scaleY ?: 1.0
                    VtLog.i("render", "WM_DPICHANGED: scale=%.3fx%.3f; viewport будет пересчитан по AWT configuration".format(sx, sy))
                    queueViewportResize()
                }
                3 -> queueViewportResize()
            }
        }
    }

    // Invoked on the HWND thread; always marshal to EDT and bound the pending queue.
    fun onNativePointerStatus(ok: Boolean) {
        SwingUtilities.invokeLater {
            if (!closed) {
                pointerInstalled = ok; pointerStatusCount++
                if (!ok) {
                    if (shouldCancelOnPointerAdapterLoss(mouseDown, activeKind)) cancelMouseStroke()
                    message = "Windows pointer unavailable"; canvas.repaint()
                }
            }
        }
    }

    fun onNativePointer(phase: Int, id: Int, kind: Int, eraser: Int, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float) {
        val epoch = operationEpoch
        val pending = pointerCallbacks.get()
        when (pointerOverflowAction(pending, phase)) {
            // Переполнение очереди больше НЕ отменяет штрих: раньше `cancelMouseStroke()`
            // стирал уже нарисованную линию целиком (длинный штрих = больше всего событий =
            // самый вероятный отказ). Промежуточные MOVE коалесцируются, DOWN/UP проходят.
            PointerOverflowAction.COALESCE -> {
                if (pointerOverflow.compareAndSet(false, true)) {
                    SwingUtilities.invokeLater { pointerOverflow.set(false) }
                }
                val coalesced = pointerCoalesced.incrementAndGet()
                if (coalesced - pointerCoalescedLogged >= 64) {
                    pointerCoalescedLogged = coalesced
                    // Пишем в журнал уже на EDT: этот колбэк приходит с HWND-потока, и
                    // файловый ввод-вывод здесь задерживал бы доставку событий пера.
                    SwingUtilities.invokeLater {
                        VtLog.w("input", "очередь событий пера полна (необработанных=$pending): " +
                            "промежуточные движения коалесцированы, штрих продолжается " +
                            "(всего коалесцировано=$coalesced)")
                    }
                }
                return
            }
            PointerOverflowAction.DISPATCH, PointerOverflowAction.FORCE_DISPATCH -> Unit
        }
        pointerCallbacks.incrementAndGet()
        SwingUtilities.invokeLater {
            pointerCallbacks.decrementAndGet()
            if (!closed && epoch == operationEpoch) handleNativePointer(phase, id, kind, eraser, x, y, pressure, tiltX, tiltY)
        }
    }

    private fun handleNativePointer(phase: Int, id: Int, kind: Int, eraser: Int, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float) {
        if (closed || failed || !isInteractiveSession) return
        val k = when (kind) { 0 -> PointerKind.PEN; 2 -> PointerKind.TOUCH; else -> return }
        // WinPointer подавляет синтетическую мышь. Перо в режиме правки не должно
        // оставлять мазок под прокси или менять зеркало во время запекания.
        if (editTool != null && !mouseDown) {
            if (recovering || operationLocked || finishingStroke || historyBusy || timelinePlaybackActive) return
            if (phase == 3 && editPointerId == id) {
                editPointerId = null
                editGesture.cancel()
                selectionDraft = null
                editDragging = false
                gestureStartedAtNanos = 0L
                clearDeformPreview()
                requestEditOverlay()
                return
            }
            if (!x.isFinite() || !y.isFinite() || (editPointerId != null && editPointerId != id)) return
            moveCursorFromNormalized(x, y)
            when {
                phase == HOVER_PHASE -> {
                    val now = System.nanoTime()
                    if (now - lastHoverCursorNanos >= HOVER_CURSOR_MIN_NANOS) {
                        lastHoverCursorNanos = now
                        refreshEditCursor(cursorX, cursorY)
                        requestEditOverlay()
                    }
                }
                phase == 0 && !editDragging && selectionDraft == null -> {
                    if (beginEditGesture(cursorX, cursorY)) editPointerId = id
                }
                phase == 1 && editPointerId == id -> continueEditGesture(cursorX, cursorY, false)
                phase == 2 && editPointerId == id -> {
                    editPointerId = null
                    finishEditGesture(cursorX, cursorY)
                }
            }
            return
        }
        // Кольцо-прицел обязано ходить за пером ВСЕГДА: и в воздухе (фаза HOVER), и во время
        // штриха. AWT-событий мыши для пера нет (promoted mouse подавлён), поэтому раньше
        // кольцо «замирало» на точке последнего касания мышью.
        if (x.isFinite() && y.isFinite()) {
            val info = inputPreviewLayer(latestLayerPanel)
            if (info != null && moveCursorFromNormalized(x, y) && !mouseDown) {
                // Чистое движение прицела: сцену не перерисовываем, только кольцо.
                // Во время штриха кадр и так перерисовывается — второй Present не нужен.
                refreshCursorVisual()
            }
        }
        if (phase == HOVER_PHASE) return
        if (recovering || operationLocked) return
        if (!x.isFinite() || !y.isFinite() || !validPointerSample(phase, id, pressure, tiltX, tiltY, eraser)) {
            if (shouldCancelMalformedPointer(mouseDown, activeId, activeKind, id, k)) cancelMouseStroke()
            return
        }
        if (phase == 0) {
            if (timelinePlaybackActive || mouseDown || finishingStroke || historyBusy || latestLayerPanel.selecting || !activeLayerIsVisible) return
            val info = inputPreviewLayer(latestLayerPanel) ?: return
            if (!readPointFromNormalized(x, y, info)) return
            if (pendingPointX < 0f || pendingPointY < 0f || pendingPointX >= info.width || pendingPointY >= info.height) return
            mouseDown = true; activeId = id; activeKind = k; strokeTool = if (eraser != 0) StrokeTool.ERASER else tool
        } else if (!mouseDown || activeId != id || activeKind != k) return
        val info = inputPreviewLayer(latestLayerPanel) ?: return cancelMouseStroke()
        if (!readPointFromNormalized(x, y, info)) return cancelMouseStroke()
        val pointX = pendingPointX
        val pointY = pendingPointY
        lastPointX = pointX; lastPointY = pointY
        lastPressure = if (k == PointerKind.PEN) pressure else if (pressure > 0f) pressure else 1f
        lastTiltX = tiltX; lastTiltY = tiltY
        when (phase) {
            0 -> queueInput(PenPhase.DOWN, pointX, pointY)
            1 -> queueInput(PenPhase.MOVE, pointX, pointY)   // переполнение коалесируется
            2, 3 -> {
                mouseDown = false; finishingStroke = true
                queueInput(if (phase == 2) PenPhase.UP else PenPhase.CANCEL, pointX, pointY)
            }
        }
    }

    /**
     * Переводит нормализованные координаты пера (0..1) в пиксели компонента.
     * Возвращает true, если позиция изменилась на заметную величину.
     */
    private fun moveCursorFromNormalized(x: Float, y: Float): Boolean {
        val w = canvas.width.takeIf { it > 0 } ?: return false
        val h = canvas.height.takeIf { it > 0 } ?: return false
        val px = (x * w).coerceIn(0f, (w - 1).toFloat())
        val py = (y * h).coerceIn(0f, (h - 1).toFloat())
        val moved = abs(px - cursorX) >= 0.5f || abs(py - cursorY) >= 0.5f || !cursorVisible
        cursorX = px.roundToInt()
        cursorY = py.roundToInt()
        cursorVisible = true
        return moved
    }

    /** Пока true — пользователь только что менял размер кисти: прицел показывает новый размер. */
    private var sizePreviewUntilNanos = 0L

    private fun sizePreviewActive(): Boolean = System.nanoTime() < sizePreviewUntilNanos

    /** Кольцо нужно, когда курсор на холсте или сразу после смены размера кисти. */
    private fun ringWanted(): Boolean =
        editTool == null && (cursorVisible || sizePreviewActive()) && !timelinePlaybackActive && studioTool.strokeTool != null

    /** Гасит прицел через полторы секунды после последнего изменения размера. */
    private val sizePreviewTimer = Timer(120) { sizePreviewTick() }

    private fun sizePreviewTick() {
        if (sizePreviewActive()) return
        sizePreviewTimer.stop()
        if (!cursorVisible) refreshCursorVisual()
    }

    internal fun showBrushSizePreview() {
        sizePreviewUntilNanos = System.nanoTime() + 1_500_000_000L
        if (!sizePreviewTimer.isRunning) sizePreviewTimer.start()
        refreshCursorVisual()
    }

    /**
     * Дешёвое обновление прицела: в режиме окна достаточно пере-презентовать последний кадр
     * с новым кольцом (без пересчёта сцены), в AWT-режиме — перерисовать только область кольца.
     */
    private fun refreshCursorVisual() {
        if (presentMode) {
            pushCursorRing()
            redrawCursorRing()
        } else {
            repaintCursorArea()
        }
    }

    @Volatile private var ringRedrawPending = false
    /** Последнее состояние прицела кисти: применяется рабочим потоком перед кадром. */
    @Volatile private var ringDirty = false
    /** Когда прицел последний раз уходил в Present: ограничивает частоту, а не «копит». */
    @Volatile private var ringPresentedNanos = 0L
    /** Отложенный повтор прицела через остаток интервала (EDT, одна штука). */
    private var ringRetryTimer: javax.swing.Timer? = null
    @Volatile private var ringSnapshot = RingSnapshot(false, 0f, 0f, 0f, 0f)
    private data class RingSnapshot(val visible: Boolean, val x: Float, val y: Float, val radius: Float, val width: Float)
    @Volatile private var busySinceNanos = 0L

    /**
     * Сторож кадра: если задача забрала «busy», но на рабочем потоке уже ничего не
     * выполняется, конвейер залип (чёрный холст, «Starting Direct3D 11» на экране).
     * Тогда снимаем блокировку и просим кадр заново.
     */
    private val frameWatchdog = Timer(2000) { checkFrameStall() }.apply { isRepeats = true }

    /** Время последнего события штриха: по нему ловится «залипший» mouseDown. */
    @Volatile private var lastStrokeActivityNanos = 0L

    /**
     * Сторож залипшего штриха (EDT).
     *
     * Потерянный `WM_POINTERUP` (переключение окна, отвалившийся драйвер пера) оставлял
     * `mouseDown = true` навсегда: холст переставал обновляться, а каждая отмена отклонялась
     * как «штрих не завершён» — со стороны это выглядело как «Ctrl+Z опять не работает».
     * Тот же признак ловится здесь, и штрих принудительно завершается.
     */
    private val strokeWatchdog = Timer(2000) { checkStuckStroke() }.apply { isRepeats = true }

    private fun checkStuckStroke() {
        if (closed || failed) return
        val last = lastStrokeActivityNanos
        if (last != 0L && System.nanoTime() - last < 4_000_000_000L) return
        if (mouseDown) {
            // Событий не было вовсе — это худший случай залипания, а не «свежий» штрих.
            val idle = if (last == 0L) Long.MAX_VALUE else System.nanoTime() - last
            if (stuckStrokeAction(mouseDown, idle, limitNanos = 4_000_000_000L) ==
                StuckStrokeAction.FINISH
            ) {
                // Раньше здесь была отмена — и вся линия стиралась. Пауза «подумать» над
                // холстом с зажатым пером для длинного штриха нормальна, поэтому теперь
                // штрих завершается обычным UP: пиксели и шаг Undo остаются.
                mouseDown = false
                finishingStroke = true
                queueInput(PenPhase.UP, lastPointX, lastPointY)
                VtLog.w("render", "штрих «залип»: 4 c без событий пера — завершён обычным UP " +
                    "(рисунок сохранён, история доступна)")
                return
            }
            return
        }
        // Второй случай того же залипания: `finishingStroke` ждал последний сэмпл из
        // очереди, а воркер уже закрыл хост и событие потерялось. Флаг оставался
        // выставленным, `strokePending()` блокировал любые правки, а undo/redo вечно
        // откладывались. Здесь он снимается по тишине, как и сам штрих.
        // Пока едет отложенный снимок области, штрих завершается штатно (его доводит
        // кадр воркера), поэтому «залипанием» это не считается.
        if (finishingStroke && !pendingPatchWaiting && inputBacklog == 0 && !historyBusy) {
            finishingStroke = false
            VtLog.w("stroke", "«штрих в полёте» не завершился: 4 c без событий — флаг снят, история снова доступна")
            pendingHistory.poll()?.let { undoSmart(it.redo) }
        }
    }

    private fun checkFrameStall() {
        if (closed || failed || !busy) return
        val since = busySinceNanos
        if (since == 0L) return
        if (System.nanoTime() - since < 4_000_000_000L) return
        if (taskName.isNotEmpty()) return // задача реально идёт — не мешаем
        // Кадр потерялся: раньше флаг busy оставался выставленным навсегда, и холст
        // становился чёрным (а на экране висело «Starting Direct3D 11»).
        VtLog.w("render", "кадр не пришёл за 4 c и очередь пуста — снимаем блокировку и просим кадр заново")
        busy = false
        busySinceNanos = 0L
        dirty = true
        invalidateFrame()
    }

    /**
     * В режиме окна кольцо живёт в back buffer, поэтому его сдвиг = повторный Present
     * последнего кадра. Сцену при этом не пересчитываем: иначе каждое движение пера
     * запускало бы полный кадр (отсюда были лаги на холсте).
     */
    private fun redrawCursorRing() {
        val handle = host
        if (!presentMode || handle == 0L || closed) return
        // Прицел — не сцена: частоту его Present ограничиваем, иначе на быстром движении
        // пера рабочий поток занят только пере-презентацией кольца, а оттиски ждут в
        // очереди (это и было «рисование лагает»). Пропущенный кадр не теряется: остаток
        // интервала дожидается одноразовым таймером, а не выбрасывается.
        val now = System.nanoTime()
        if (!ringPresentAllowed(now - ringPresentedNanos)) {
            scheduleRingRetry(now - ringPresentedNanos)
            ringDirty = true
            return
        }
        ringDirty = true
        // Раньше при занятом рабочем потоке запрос ПРОСТО ВЫБРАСЫВАЛСЯ: кольцо замирало
        // на старой позиции и «залипало», пока не придёт следующий кадр. Теперь запрос
        // копится (ringDirty) и дорисовывается в конце текущей задачи — как у Krita, где
        // обновление курсора коалесцируется, а не теряется.
        if (ringRedrawPending) return
        ringRedrawPending = true
        worker.execute {
            try {
                var guard = 0
                // Не больше двух колец на задачу: остальное доводит отложенный повтор,
                // иначе цикл из 64 Present'ов задерживал обработку штриха на секунды.
                while (ringDirty && !closed && guard++ < RING_PRESENTS_PER_TASK) {
                    ringDirty = false
                    applyRingOnWorker(handle)
                    if (!presentMode) break
                    NativeSmoke.redrawCursorRing(handle)
                    ringPresentedNanos = System.nanoTime()
                }
            } catch (e: Throwable) {
                VtLog.w("render", "кольцо курсора: present не удался (${e.message}) — переходим на AWT-кадр")
                dropPresentMode(handle, "кольцо курсора: ${e.message}")
                SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
            } finally {
                ringRedrawPending = false
                if (ringDirty && !closed) SwingUtilities.invokeLater { if (!closed) redrawCursorRing() }
            }
        }
    }

    /**
     * EDI: отложенный повтор прицела ровно через остаток интервала.
     *
     * Нужен, чтобы ограничение частоты не превращалось в «кольцо замерло»: последняя позиция
     * пера всё равно доедет до экрана, но не чаще [RING_MIN_PRESENT_NANOS].
     */
    private fun scheduleRingRetry(idleNanos: Long) {
        if (closed) return
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { if (!closed) scheduleRingRetry(idleNanos) }
            return
        }
        if (ringRetryTimer?.isRunning == true) return
        val delay = ringRetryDelayMillis(idleNanos)
        if (delay <= 0) {
            redrawCursorRing()
            return
        }
        val timer = javax.swing.Timer(delay) { event ->
            (event.source as? javax.swing.Timer)?.stop()
            ringRetryTimer = null
            if (!closed) redrawCursorRing()
        }
        timer.isRepeats = false
        timer.isCoalesce = true
        timer.start()
        ringRetryTimer = timer
    }

    /**
     * Прицел кисти: состояние кольца задаётся на рабочем потоке.
     *
     * Раньше `setCursorRing` вызывался прямо с EDT параллельно с `Present` воркера:
     * координаты и радиус могли разойтись (кольцо прыгало) или остаться от прошлого
     * положения (визуально «курсор не пропадает»). Теперь EDT только складывает снимок,
     * а в натив он попадает перед кадром — в том же потоке, что и презентация.
     */
    private fun applyRingOnWorker(handle: Long) {
        if (handle == 0L) return
        noteD3DAccess("ring")
        val ring = ringSnapshot
        NativeSmoke.setCursorRing(handle, ring.visible, ring.x, ring.y, ring.radius, ring.width)
    }

    private fun publishRing(visible: Boolean, x: Float, y: Float, radius: Float, width: Float) {
        ringSnapshot = RingSnapshot(visible, x, y, radius, width)
        ringDirty = true
    }

    /**
     * Отдаёт кадр на экран через CPU и планирует повторную попытку привязать окно.
     *
     * Раньше любой сбой present-пути (resize, исключение, кольцо курсора) навсегда ставил
     * `presentSwapsEnabled = false`: приложение до перезапуска рисовало полный кадр через
     * readback — на большом PSD это «2 fps» и мусорные пиксели на холсте. Теперь поверхность
     * сначала отцепляется (нативный рендерер возвращается к CPU-кадру), а привязка
     * повторяется с нарастающей паузой.
     */
    /** Раз в ~5 c пишет фактическую частоту кадров: по ней видно и лаги, и смену present-пути. */
    /** EDT: стоимость одного кадра оверлея (базовый кадр + рамка/сетка). */
    private fun noteOverlayPaint(nanos: Long) {
        overlayPaintNanos += nanos
        overlayPaintCount++
        if (nanos > overlayPaintMaxNanos) overlayPaintMaxNanos = nanos
    }

    private fun noteFrameForFpsLog() {
        val now = System.nanoTime()
        if (fpsWindowStartNanos == 0L) {
            fpsWindowStartNanos = now
            fpsWindowFrames = 0
        }
        fpsWindowFrames++
        val elapsedMs = (now - fpsWindowStartNanos) / 1_000_000.0
        if (elapsedMs < 5_000.0) return
        val fps = fpsWindowFrames * 1000.0 / elapsedMs
        // В строку добавлен состав кадра: по ней видно, включена ли калька и какой холст
        // считается, когда пользователь присылает «всё жёлтое» — иначе причину не найти.
        val transform = (canvas.graphicsConfiguration ?: graphicsConfiguration)?.defaultTransform
        val dpiScaleX = transform?.scaleX ?: 1.0
        val dpiScaleY = transform?.scaleY ?: 1.0
        // Спринт 30: в строку добавлены стоимости оверлея и живого превью деформации —
        // по ним видно, что режим правки больше не упирается в полный кадр.
        VtLog.i("render", "%.1f кадр/с (%.0f мс, present=%b, %dx%d, dpi=%.2fx%.2f, холст=%dx%d, слоёв=%d, калька=%s/%d, зум=%.2f, оверлей=%.1f мс, деформация=%.1f мс, %s)".format(
            fps, elapsedMs, presentMode, hostWidth, hostHeight, dpiScaleX, dpiScaleY,
            activeCanvasWidth, activeCanvasHeight,
            latestLayerPanel.layers.size,
            if (onionSettings.enabled) "вкл" else "выкл", onionImages.count,
            cameraZoom,
            lastOverlayMillis,
            lastDeformMillis,
            lastFrameStats.ifEmpty { "нативный кадр ещё не отчитался" },
        ))
        // Спринт 32.2: одна строка на окно про EDT-рисование оверлея. Если average/max растут,
        // значит окно упирается в отрисовку, а не в рендер (копии кадра/слоя уже уменьшены).
        if (editTool != null && overlayPaintCount > 0L) {
            VtLog.i(
                "edit",
                "EDT-рисование оверлея: ${overlayPaintCount} кадров, avg " +
                    "%.1f мс, max %.1f мс".format(
                        overlayPaintNanos / 1_000_000.0 / overlayPaintCount,
                        overlayPaintMaxNanos / 1_000_000.0,
                    ),
            )
            overlayPaintNanos = 0L
            overlayPaintCount = 0L
            overlayPaintMaxNanos = 0L
        }
        // Отдельная строка про штрих: длительность самого штриха и стоимость его завершения.
        // Без неё «кисть отстаёт» не отличить от «Undo-снимок тормозит».
        if (lastStrokeMillis > 0L) {
            VtLog.i("stroke", "последний штрих: длительность=$lastStrokeMillis мс, " +
                "завершение=$lastStrokePatchMillis мс")
            // Строка нужна один раз: иначе она повторялась бы каждую секунду до нового штриха.
            lastStrokeMillis = 0L
        }
        fpsWindowStartNanos = now
        fpsWindowFrames = 0
    }

    /**
     * Шаг, на котором сейчас считается кадр. Попадает в лог при падении: раньше в сообщении
     * было только имя класса исключения («IllegalStateException»), поэтому причину сбоя
     * present-пути невозможно было понять даже по логу.
     */
    @Volatile private var frameStep = ""

    /**
     * Сколько кадров подряд упало с исключением. Первые попытки лечатся на месте: раньше
     * любое исключение кадра переводило превью в «failed», холст замирал, управление
     * пропадало до создания нового проекта.
     */
    @Volatile private var frameFailures = 0

    /** Уже пробовали «безопасный режим» (только CPU-кадры) в текущей серии сбоев. */
    @Volatile private var frameSafeModeTried = false

    /** Ручной перезапуск превью: рабочий поток пересоздаст хост на следующем кадре. */
    @Volatile private var forceHostRecreate = false

    /** Сколько автоматических попыток вернуть прямой вывод уже сделано. */
    @Volatile private var presentRetryAttempts = 0

    /** Один раз и только в лог: автоповторы кончились, прямой вывод не вернулся. */
    @Volatile private var presentRetryExhaustedLogged = false

    /**
     * Нажатия Ctrl+Z/Ctrl+Y, пришедшие, пока применялось предыдущее (только EDT).
     * Очередь команд вместо счётчика: важен порядок, в котором пользователь жал.
     */
    private val pendingHistory = HistoryCommandQueue()

    /**
     * Worker: пересоздаёт нативный хост, не теряя документ.
     *
     * Нужен, когда кадр падает повторно: закрытый/залипший present-путь или хост в
     * полусломанном состоянии. Текстуры заново загружаются из модели (правки на месте),
     * поэтому «зависший холст» лечится сам, без создания нового проекта.
     */
    private fun rebuildHostKeepingSession(pixelWidth: Int, pixelHeight: Int): Boolean {
        val w = pixelWidth.coerceAtLeast(1)
        val h = pixelHeight.coerceAtLeast(1)
        return runCatching {
            val old = host
            host = 0L
            hostReady = false
            presentMode = false
            if (old != 0L) runCatching { NativeSmoke.closeHost(old) }
            recoveryEpoch++ // вход, поставленный в очередь для старого хоста, больше не нужен
            host = if (triangle) NativeSmoke.createTriangleHost(w, h) else NativeSmoke.createHost(w, h)
            applyPressureResponse(host)
            hostWidth = w
            hostHeight = h
            hostReady = true
            uploadedLayerGenerations.clear()
            uploadedCelBuffers.clear()
            onionBuiltRevision = -1
            cameraDirty = true
            session?.let { syncSessionToHost(it, reloadAllTextures = true) }
            presentSwapsEnabled = presentAllowed
            presentRetryDelayMs = 2_000L
            presentRetryAt = System.nanoTime() + 500_000_000L
            VtLog.i("render", "хост пересоздан после сбоя кадра ${w}x$h: документ и правки сохранены")
            true
        }.getOrElse {
            VtLog.e("render", "пересоздание хоста после сбоя кадра не удалось: ${diagnosticText(it.message)}", it)
            false
        }
    }

    /**
     * Планирует кадр к моменту повторной привязки окна.
     *
     * Раньше present возвращался только если пользователь сам вызывал перерисовку: после
     * любого сброса приложение оставалось на медленном CPU-кадре до первого штриха.
     */
    private fun schedulePresentRetry() {
        if (closed || failed || !presentSwapsEnabled || presentHwnd == 0L) return
        // Окно тянут: пока размер не устоялся, привязка окна обречена, а каждая
        // неудача удваивала паузу — на ресайзе это съедало все попытки за пару
        // секунд, и приложение оставалось на CPU-кадре (0,5 кадра/с) до перезапуска.
        // Такие повторы не считаем попытками.
        val settling = System.nanoTime() - lastSizeChangeNanos < ResizeSmoothing.SETTLE_MILLIS * 1_000_000L
        if (settling) {
            javax.swing.Timer(ResizeSmoothing.SETTLE_MILLIS.toInt() + 40) {
                if (!closed && !failed && !presentMode) invalidateFrame()
            }.apply { isRepeats = false; start() }
            return
        }
        // Без предела неудачная привязка окна заставляла бы считать кадры вечно (холст
        // «дышит», приложение ест CPU, а тест «idle не рендерит» падает).
        if (presentRetryAttempts >= MAX_PRESENT_RETRY_ATTEMPTS) {
            if (!presentRetryExhaustedLogged) {
                presentRetryExhaustedLogged = true
                VtLog.w("render", "прямой вывод не вернулся за $MAX_PRESENT_RETRY_ATTEMPTS попыток: " +
                    "остаёмся на CPU-кадре (кнопка «Перезапустить превью» вернёт прямой вывод)")
            }
            return
        }
        presentRetryAttempts++
        val delay = ((presentRetryAt - System.nanoTime()) / 1_000_000L).coerceIn(60L, 4_000L).toInt()
        javax.swing.Timer(delay) {
            if (!closed && !failed && !presentMode) invalidateFrame()
        }.apply { isRepeats = false; start() }
    }

    private fun dropPresentMode(handle: Long, reason: String, penalize: Boolean = true) {
        if (presentMode) {
            VtLog.w("render", "present-путь отключён ($reason): кадр через CPU, повторная попытка через " +
                "${presentRetryDelayMs} мс")
        }
        presentMode = false
        // Прицел рисуется прямо в буфер окна: после отцепления его некому перерисовать,
        // и на CPU-кадре он остался бы «призраком» прошлого кадра.
        // Кольцо гасится через снимок (см. publishRing): нативный вызов делает тот поток,
        // который сейчас владеет хост-поверхностью.
        publishRing(false, 0f, 0f, 0f, 0f)
        ringDirty = false
        if (!SwingUtilities.isEventDispatchThread()) runCatching { applyRingOnWorker(handle) }
        runCatching { if (handle != 0L) NativeSmoke.detachPresentSurface(handle) }
        // После отцепления нативный рендерер обязан вернуться к CPU-кадру: иначе
        // renderHostDirect отдаёт пиксели, которых никто не заполняет (на экране — мусор).
        val stillPresenting = runCatching { handle != 0L && NativeSmoke.presentsToWindow(handle) }.getOrDefault(false)
        if (stillPresenting) VtLog.w("render", "поверхность окна не отцепилась: кадр может быть устаревшим")
        presentSwapsEnabled = EditModePolicy.usePresentPath(editTool != null, presentAllowed, gpuOverlayAvailable)
        presentRetryAt = System.nanoTime() + presentRetryDelayMs * 1_000_000L
        // Отказ без вины present-пути (например, просто нет CPU-кадра после ресайза)
        // не должен удлинять паузу до повторной привязки.
        if (penalize) presentRetryDelayMs = (presentRetryDelayMs * 2).coerceAtMost(30_000L)
        if (SwingUtilities.isEventDispatchThread()) schedulePresentRetry()
        else SwingUtilities.invokeLater { if (!closed) schedulePresentRetry() }
    }

    /** Перерисовка только прямоугольника вокруг кольца: полный repaint холста на каждое движение пера — это лаги. */
    private fun repaintCursorArea() {
        val w = canvas.width.takeIf { it > 0 } ?: return
        val h = canvas.height.takeIf { it > 0 } ?: return
        val layer = inputPreviewLayer(latestLayerPanel)
        val radius = if (layer != null) {
            previewScreenBrushRadius(
                brushRadius, w, h, (frame?.width ?: w), (frame?.height ?: h),
                if (compositeSession) activeCanvasWidth else layer.width,
                if (compositeSession) activeCanvasHeight else layer.height,
                cameraZoom,
            ).toInt()
        } else 0
        val pad = radius + 4
        canvas.repaint(cursorX - pad, cursorY - pad, pad * 2 + 8, pad * 2 + 8)
    }

    internal fun lockOperations(): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || strokePending() || latestLayerPanel.selecting) return false
        operationEpoch++
        operationLocked = true
        return true
    }

    internal fun unlockOperations() {
        check(SwingUtilities.isEventDispatchThread())
        operationEpoch++ // discard native callbacks enqueued while locked, even if processed later
        operationLocked = false
    }

    internal fun strokePending(): Boolean = mouseDown || finishingStroke || historyBusy || inputBacklog != 0 || pointerCallbacks.get() != 0

    /**
     * Можно ли прямо сейчас применить отмену/повтор.
     *
     * Нужен вызывающему (очередь отложенных команд главного окна): раньше `Ctrl+Z`,
     * нажатый до готовности документа, «применялся» к пустой сессии и молча пропадал.
     * Теперь команда ждёт в очереди, пока превью не подтвердит готовность.
     */
    internal fun historyReady(): Boolean {
        if (!SwingUtilities.isEventDispatchThread()) return false
        // Признак готовности — опубликованный список слоёв, а не «loaded»: в композитной
        // сессии PSD флаг открытия может не выставляться, и отмена оказалась бы заблокирована.
        // Запекание/откат пикселей в очереди: `Ctrl+Z` сейчас отменил бы ключ, но не картинку
        // (снимок «до» ещё не приложен к записи). Команда подождёт один такт, а не испортит историю.
        if (deformPending.get() != 0) return false
        return !closed && !failed && !recovering && latestLayerPanel.layers.isNotEmpty() && !strokePending()
    }
    internal fun releasePointerForSmoke() = detachPointer()
    internal fun probePointer(): Boolean = pointerAdapter != 0L && NativeSmoke.probePointerAdapter(pointerAdapter)
    internal fun syntheticMouse(x: Int, y: Int, dragToX: Int? = null, dragToY: Int? = null) {
        val now = System.currentTimeMillis()
        canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, now, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1))
        if (dragToX != null && dragToY != null) {
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_DRAGGED, now + 8, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, dragToX, dragToY, 1, false, MouseEvent.BUTTON1))
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_RELEASED, now + 16, 0, dragToX, dragToY, 1, false, MouseEvent.BUTTON1))
        } else {
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_RELEASED, now + 8, 0, x, y, 1, false, MouseEvent.BUTTON1))
        }
    }

    /** Canvas geometry shared by the input mapping and the on-screen cursor. */
    private data class CanvasGeometry(
        val imageWidth: Int,
        val imageHeight: Int,
        val canvasWidth: Int,
        val canvasHeight: Int,
        val layerOffsetX: Int,
        val layerOffsetY: Int,
        val componentWidth: Int,
        val componentHeight: Int,
    )

    private fun canvasGeometry(info: LayerInfo): CanvasGeometry? {
        val image = frame ?: return null
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        if (compW <= 0 || compH <= 0) return null
        return CanvasGeometry(
            imageWidth = image.width,
            imageHeight = image.height,
            canvasWidth = if (compositeSession) activeCanvasWidth else info.width,
            canvasHeight = if (compositeSession) activeCanvasHeight else info.height,
            layerOffsetX = if (compositeSession) activeLayerOffsetX else 0,
            layerOffsetY = if (compositeSession) activeLayerOffsetY else 0,
            componentWidth = compW,
            componentHeight = compH,
        )
    }

    /** Canvas point -> renderer pixels, mirroring Renderer::viewAffine including zoom/pan/rotation/flip. */
    private fun canvasToFrame(geometry: CanvasGeometry, canvasX: Float, canvasY: Float): Pair<Float, Float> {
        val fit = 0.95 * kotlin.math.min(
            geometry.imageWidth.toDouble() / geometry.canvasWidth,
            geometry.imageHeight.toDouble() / geometry.canvasHeight,
        )
        val originX = (geometry.imageWidth - geometry.canvasWidth * fit) * 0.5
        val originY = (geometry.imageHeight - geometry.canvasHeight * fit) * 0.5
        val centerX = geometry.imageWidth * 0.5
        val centerY = geometry.imageHeight * 0.5
        val theta = cameraRotationDeg.toDouble() * 0.017453292519943295
        val c = kotlin.math.cos(theta)
        val s = kotlin.math.sin(theta)
        val sfx = if (cameraFlipX) -1.0 else 1.0
        val sfy = if (cameraFlipY) -1.0 else 1.0
        val a00 = c * sfx
        val a01 = -s * sfy
        val a10 = s * sfx
        val a11 = c * sfy
        val ex = originX - centerX
        val ey = originY - centerY
        val tx = centerX + cameraZoom.toDouble() * (a00 * ex + a01 * ey) + cameraPanX.toDouble()
        val ty = centerY + cameraZoom.toDouble() * (a10 * ex + a11 * ey) + cameraPanY.toDouble()
        val k = cameraZoom.toDouble() * fit
        val frameX = k * (a00 * canvasX + a01 * canvasY) + tx
        val frameY = k * (a10 * canvasX + a11 * canvasY) + ty
        return frameX.toFloat() to frameY.toFloat()
    }

    /** Compute screen client coordinates corresponding to the center of the currently selected layer. */
    internal fun activeLayerScreenCenter(): Pair<Int, Int>? {
        val info = inputPreviewLayer(latestLayerPanel) ?: return null
        val geometry = canvasGeometry(info) ?: return null
        val canvasX = geometry.layerOffsetX + info.width * 0.5f
        val canvasY = geometry.layerOffsetY + info.height * 0.5f
        val (frameX, frameY) = canvasToFrame(geometry, canvasX, canvasY)
        val sx = (frameX * geometry.componentWidth / geometry.imageWidth).toInt()
            .coerceIn(0, geometry.componentWidth - 1)
        val sy = (frameY * geometry.componentHeight / geometry.imageHeight).toInt()
            .coerceIn(0, geometry.componentHeight - 1)
        return sx to sy
    }

    /** Smoke-only: zooms and pans the camera so the selected layer covers the viewport centre.
     * A composited giant PSD is fitted into a few hundred pixels, which leaves a 16-pixel layer smaller
     * than a single screen pixel, so synthetic pointer input could never land inside the layer. */
    internal fun focusActiveLayerForSmoke(zoom: Float): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (!zoom.isFinite() || zoom <= 0f) return false
        val info = inputPreviewLayer(latestLayerPanel) ?: return false
        val geometry = canvasGeometry(info) ?: return false
        cameraZoom = clampZoom(zoom)
        cameraDirty = true
        val canvasX = geometry.layerOffsetX + info.width * 0.5f
        val canvasY = geometry.layerOffsetY + info.height * 0.5f
        val (frameX, frameY) = canvasToFrame(geometry, canvasX, canvasY)
        // Pan is additive in the view affine, so this recentres the layer centre on the image centre.
        setPan(
            geometry.imageWidth * 0.5f - (frameX - cameraPanX),
            geometry.imageHeight * 0.5f - (frameY - cameraPanY),
        )
        publishCamera()
        return true
    }

    internal fun setTool(value: StrokeTool) {
        check(SwingUtilities.isEventDispatchThread())
        if (mouseDown) cancelMouseStroke()
        tool = value
    }

    /** Painting/pick/pan/zoom mode chosen in the left tool dock. */
    internal fun setStudioTool(value: StudioTool) {
        check(SwingUtilities.isEventDispatchThread())
        if (mouseDown) cancelMouseStroke()
        studioTool = value
        value.strokeTool?.let { tool = it }
        panAnchor = null
        canvas.repaint()
        refreshCanvasCursor()
    }

    /**
     * Системный курсор над холстом полностью скрыт: остаётся только контурное кольцо прицела,
     * которое рисует рендерер (инверсия цвета под контуром). Раньше на холсте висела стрелка
     * или перекрестие, а стилус вообще оставлял системную стрелку, потому что не присылал
     * AWT mouseMoved.
     */
    // --- Sprint 28: инструмент правки, проекция и жест -------------------------------

    /** Рамка выводится в back buffer. Документ не меняется до первого движения. */
    internal fun setEditTool(value: EditTool?) {
        check(SwingUtilities.isEventDispatchThread())
        if (editTool == value) return
        editPointerId = null
        val switchStartedAt = System.nanoTime()
        if (editGesture.isDragging) {
            editGesture.cancel()
            gestureStartedAtNanos = 0L
            editDragging = false
            editLiveTransform = TransformState.IDENTITY
            editLiveGrid = null
            // Отменённый жест не попал в ключ: превью обязано вернуться к пикселям слоя,
            // иначе человек видит слой «сдвинутым», а в проекте этого сдвига нет.
            clearDeformPreview()
            deformPrevTransform = TransformState.IDENTITY
            deformPrevGrid = null
            deformPrevPivot = null
            VtLog.i("deform", "жест отменён сменой инструмента: превью возвращено к пикселям слоя")
        }
        if (selectionDraft != null) selectionDraft = null
        editTool = value
        prepareAutoGrid()
        editHoverTarget = EditTarget.NONE
        editLiveGrid = null
        presentSwapsEnabled = EditModePolicy.usePresentPath(value != null, presentAllowed, gpuOverlayAvailable)
        if (value != null) {
            VtLog.i("edit", "инструмент=${value.name}, present=$presentMode, слой по требованию")
            requestEditOverlay()
        } else {
            handDeformLayerBackToComposite("выход из инструмента", rebindPresent = true)
            if (!presentMode) canvas.repaint()
        }
        refreshCanvasCursor()
        // Спринт 32.2: переключение инструмента — работа EDT; в журнале видно, уложилось ли оно
        // в порог отклика (при активном источнике деформации readback слоя идёт на воркере).
        val switchMs = (System.nanoTime() - switchStartedAt) / 1_000_000
        VtLog.i("edit", "переключение инструмента ${value?.name ?: "выключен"}: EDT $switchMs мс")
    }

    /**
     * Спринт 29-fix: сброс состояния правки при смене документа.
     *
     * Новый проект не должен наследовать инструмент, жест, базовый кадр, ключи и размеры
     * предыдущего: именно это давало «сжатый»/битый холст и жёлтый кадр после повторного
     * создания проекта при включённом Transform/Mesh/Warp.
     */
    internal fun resetForNewDocument(plan: EditSessionResetPlan = EditSessionResetPlan.FOR_NEW_DOCUMENT) {
        check(SwingUtilities.isEventDispatchThread())
        // Спринт 33: буфер пикселей за рамкой принадлежит прошлому документу.
        if (plan.clearOverlay) setOverscan(null)
        if (plan.cancelGesture) {
            editPointerId = null
            if (editGesture.isDragging) editGesture.cancel()
            editDragging = false
        }
        if (plan.clearTool) {
            editTool = null
            refreshCanvasCursor()
            onEditToolReset?.invoke()
        }
        if (plan.clearOverlay) {
            editHoverTarget = EditTarget.NONE
            editLiveGrid = null
            editLiveTransform = TransformState.IDENTITY
            selectionDraft = null
            // Спринт 32: пиксели и исключение слоя принадлежат прошлому документу — новый
            // не должен начинаться «внутри» чужой правки. Та же транзакция выхода, что и у кнопки
            // инструмента, но без привязки present: кадр нового документа закажет open-путь.
            handDeformLayerBackToComposite("новый документ", rebindPresent = false)
        }
        if (plan.clearBaseFrame) {
            frame = null
            frameSignature = 0L
        }
        if (plan.resetHostSize) {
            // Размеры пересчитает рабочий поток от нового документа: старые значения давали
            // рассинхрон «кадр 128×128, холст 1024×768».
            hostWidth = 0
            hostHeight = 0
        }
        if (plan.restorePresent) {
            presentSwapsEnabled = presentAllowed
            presentRetryAt = 0L
            presentRetryDelayMs = 2_000L
        }
        lastComposeAtMs = 0L
        dirty = true
        VtLog.i(
            "edit",
            "сброс правки под новый документ: инструмент=null, кадр=${if (plan.clearBaseFrame) "сброшен" else "оставлен"}, " +
                "present=${presentSwapsEnabled}, ключи=${if (plan.clearTimelineKeys) "сброшены" else "из файла"}",
        )
        canvas.repaint()
    }

    /** Привязка present-поверхности «здесь и сейчас» (рабочий поток). */
    private fun attachPresentNow(reason: String) {
        if (presentHwnd == 0L || host == 0L) return
        val attached = runCatching {
            noteD3DAccess("attach")
            NativeSmoke.attachPresentSurface(host, presentHwnd)
        }.getOrDefault(false)
        if (attached) {
            presentMode = true
            presentRetryDelayMs = 2_000L
            presentRetryAttempts = 0
            presentRetryExhaustedLogged = false
            VtLog.i("render", "прямой вывод возвращён ($reason)")
            SwingUtilities.invokeLater { if (!closed && !failed) { dirty = true; requestFrame() } }
        } else {
            VtLog.w("render", "прямой вывод не вернулся ($reason): остаёмся на CPU-кадре")
            dropPresentMode(host, reason, penalize = false)
        }
    }

    /** Переход «экран ↔ холст» с учётом зума, панорамы, поворота и масштаба компонента. */
    private fun editProjection(): CanvasProjection? {
        val info = inputPreviewLayer(latestLayerPanel) ?: return null
        val geometry = canvasGeometry(info) ?: return null
        val imageW = geometry.imageWidth.toFloat().takeIf { it > 0f } ?: return null
        val imageH = geometry.imageHeight.toFloat().takeIf { it > 0f } ?: return null
        val sx = geometry.componentWidth.toFloat() / imageW
        val sy = geometry.componentHeight.toFloat() / imageH
        fun raw(point: ImagePoint): ImagePoint {
            val (fx, fy) = canvasToFrame(geometry, point.x, point.y)
            return ImagePoint(fx * sx, fy * sy)
        }
        val origin = raw(ImagePoint(0f, 0f))
        val ex = raw(ImagePoint(1f, 0f))
        val ey = raw(ImagePoint(0f, 1f))
        val a = ex.x - origin.x
        val b = ey.x - origin.x
        val c = ex.y - origin.y
        val d = ey.y - origin.y
        val det = a * d - b * c
        val scaleLength = kotlin.math.hypot(a.toDouble(), c.toDouble()).toFloat()
        return object : CanvasProjection {
            override fun canvasToScreen(point: ImagePoint): ImagePoint = raw(point)

            override fun screenToCanvas(point: ImagePoint): ImagePoint {
                if (kotlin.math.abs(det) < 1e-6f) return ImagePoint(0f, 0f)
                val px = point.x - origin.x
                val py = point.y - origin.y
                return ImagePoint((d * px - b * py) / det, (a * py - c * px) / det)
            }

            override fun canvasPxPerScreenPx(): Float =
                if (scaleLength > 1e-6f) 1f / scaleLength else 1f
        }
    }

    private fun currentEditScene(): EditScene? {
        val scene = editSceneProvider?.invoke() ?: return null
        return scene
    }

    /** Обновить курсор по цели под мышью: одна политика на наведение и на перетаскивание. */
    private fun refreshEditCursor(screenX: Int, screenY: Int) {
        val tool = editTool ?: return
        val scene = currentEditScene()
        val projection = editProjection()
        if (scene == null || projection == null) {
            editHoverTarget = EditTarget.NONE
        } else {
            editHoverTarget = if (editGesture.isDragging) {
                editGesture.currentTarget
            } else {
                editGesture.targetAt(scene, tool, projection, ImagePoint(screenX.toFloat(), screenY.toFloat()))
            }
        }
        canvas.cursor = EditCursorPolicy.cursorFor(tool, editHoverTarget, cameraZoom, toolCursorDpiScale)
    }

    /** Нажатие кнопки по холсту в режиме правки. true — событие обработано. */
    private fun beginEditGesture(e: MouseEvent): Boolean = editPointerId != null || beginEditGesture(e.x, e.y)

    private fun beginEditGesture(x: Int, y: Int): Boolean {
        val tool = editTool ?: return false
        val scene = currentEditScene() ?: return false
        val projection = editProjection() ?: return false
        val screen = ImagePoint(x.toFloat(), y.toFloat())
        if (tool.isSelection) {
            val canvasPoint = projection.screenToCanvas(screen)
            val shape = if (tool == EditTool.SELECT_LASSO) SelectionShape.LASSO else SelectionShape.RECTANGLE
            selectionDraft = SelectionDraft(shape, canvasPoint)
            requestEditOverlay()
            return true
        }
        nodeTimer.stop()
        nodeSamples.reset(x, y)
        if (tool == EditTool.MESH || tool == EditTool.WARP) {
            val hz = canvas.graphicsConfiguration?.device?.displayMode?.refreshRate?.takeIf { it > 0 } ?: 60
            nodeTimer.initialDelay = (1000f / hz).roundToInt().coerceAtLeast(1)
        }
        val target = editGesture.begin(scene, tool, projection, screen)
        if (!target.active) {
            VtLog.w("edit", "жест ${tool.name}: промах (нет цели под курсором; рамка=${scene.hasFrame})")
            return true
        }
        // Спринт 32.2: снимок счётчиков — в конце жеста в журнал уйдёт дельта readback/композитов.
        clearDeformPreview()
        gestureStartedAtNanos = System.nanoTime()
        gesturePaints = 0
        gesturePaintNanos = 0L
        gestureQueueNanos = 0L
        gesturePresentNanos = 0L
        gestureRasterNanos = 0L
        worker.execute {
            if (closed || failed || host == 0L) return@execute
            gestureReadbacksAtStart = frameReadbacks()
            gestureLayersAtStart = NativeSmoke.layerReadbacks(host)
        }
        gestureComposesAtStart = composeCount
        // A node edit never reapplies a transform or the grid of another tool.
        val pixelBase = editSource?.takeIf {
            target.hit != EditHitKind.NODE && deformSource != null && deformPending.get() == 0
        }
        deformPrevTransform = pixelBase?.baseTransform ?: scene.transform
        deformPrevGrid = pixelBase?.baseGrid ?: scene.grid
        // EditGesture already bakes the custom pivot into a center-relative key.
        deformPrevPivot = scene.bounds?.center
        val layer = inputPreviewLayer(latestLayerPanel)
        gestureFrame = LayerDeform.CanvasFrame(
            scene.canvasWidth.roundToInt(), scene.canvasHeight.roundToInt(),
            if (compositeSession) layer?.x ?: 0 else 0,
            if (compositeSession) layer?.y ?: 0 else 0,
        )
        VtLog.i("edit", "жест ${tool.name}: цель ${target.hit} ${target.col}×${target.row}")
        editDragging = true
        editLiveTransform = scene.transform
        editLiveGrid = scene.grid
        requestEditOverlay()
        return true
    }

    /** Движение мыши с зажатой кнопкой в режиме правки. true — событие обработано. */
    private fun continueEditGesture(e: MouseEvent): Boolean =
        editPointerId != null || continueEditGesture(e.x, e.y, e.isShiftDown)

    private fun continueEditGesture(x: Int, y: Int, shift: Boolean): Boolean {
        if (editTool == null) return false
        val draft = selectionDraft
        if (draft != null) {
            val projection = editProjection() ?: return false
            selectionDraft = draft.extend(projection.screenToCanvas(ImagePoint(x.toFloat(), y.toFloat())))
            requestEditOverlay()
            return true
        }
        if (!editGesture.isDragging) return false
        if (editTool == EditTool.MESH || editTool == EditTool.WARP) {
            nodeSamples.offer(x, y)
            if (!nodeTimer.isRunning) nodeTimer.start()
        } else {
            renderEditDrag(x, y, shift, preview = true)
        }
        return true
    }

    private fun renderEditDrag(x: Int, y: Int, shift: Boolean, preview: Boolean) {
        val projection = editGesture.startProjection ?: return
        val drag = editGesture.drag(projection, ImagePoint(x.toFloat(), y.toFloat()), shift)
        if (drag.active) {
            editLiveTransform = drag.transform
            editLiveGrid = drag.grid
            // Источник нужен только если жест действительно сдвинул слой или сетку.
            if (editSource == null && (drag.transform != deformPrevTransform ||
                    drag.grid != null && drag.grid != deformPrevGrid)) {
                refreshDeformSource()
            }
            // Готовое превью само запрашивает вывод. Не отправляем старые пиксели второй раз.
            if (preview) updateDeformPreview(drag.transform, drag.grid)
        }
    }

    /** Отпускание кнопки: коммит жеста в ключи и историю. true — событие обработано. */
    private fun finishEditGesture(e: MouseEvent): Boolean = editPointerId != null || finishEditGesture(e.x, e.y)

    private fun finishEditGesture(x: Int, y: Int): Boolean {
        val draft = selectionDraft
        if (draft != null) {
            selectionDraft = null
            val committed = draft.commit()
            onSelectionChanged?.invoke(committed ?: Selection.NONE)
            requestEditOverlay()
            return true
        }
        if (!editGesture.isDragging) return false
        val tool = editTool
        nodeTimer.stop()
        if (tool == EditTool.MESH || tool == EditTool.WARP) {
            nodeSamples.offer(x, y)
            nodeSamples.drain { px, py -> renderEditDrag(px, py, false, preview = false) }
            deformPreviewRequest.set(null)
        }
        val gridAfter = editLiveGrid
        val step = editGesture.end()
        editDragging = false
        editLiveTransform = TransformState.IDENTITY
        editLiveGrid = null
        if (step != null) {
            VtLog.i("edit", "жест ${tool?.name}: шаг «${step.label}» → в историю")
            val keys = onEditCommit?.invoke(step) ?: return true
            // Спринт 30/31-fix: ключ и пиксели меняются вместе, но печётся **дельта** относительно
            // состояния на начало жеста — иначе второй жест сдвигал слой повторно.
            bakeDeform(
                previousTransform = deformPrevTransform,
                nextTransform = step.transform,
                previousGrid = deformPrevGrid,
                nextGrid = gridAfter,
                keys = keys,
            )
        } else {
            // Молча «проглоченный» жест — главная причина «Mesh/Warp не работают»: теперь он
            // виден в журнале (и в следующем коммите он либо станет шагом, либо это отмена).
            clearDeformPreview()
            VtLog.w("edit", "жест ${tool?.name}: без изменений (шаг не создан)")
        }
        val duration = (System.nanoTime() - gestureStartedAtNanos) / 1_000_000.0
        val frames = gesturePaints
        val average = gesturePaintNanos / 1_000_000.0 / frames.coerceAtLeast(1)
        val cost = 1_000_000.0 * frames.coerceAtLeast(1)
        val timings = if (presentMode) "D3D11 очередь=%.2f мс, прокси=%.2f мс, upload+Present=%.2f мс".format(
            gestureQueueNanos / cost, gestureRasterNanos / cost, gesturePresentNanos / cost,
        ) else "AWT ожидание paint=%.2f мс".format(gestureQueueNanos / cost)
        val previewMs = lastDeformMillis
        val composites = composeCount - gestureComposesAtStart
        gestureStartedAtNanos = 0L
        worker.execute {
            if (closed || failed || host == 0L) return@execute
            VtLog.i("edit", "жест ${tool?.name}: " +
                "%.1f мс, кадров=%d, fps=%.1f, кадр=%.2f мс, превью=%.2f мс".format(
                    duration, frames, frames * 1000 / duration.coerceAtLeast(1.0), average, previewMs,
                ) + ", $timings, readback=+${frameReadbacks() - gestureReadbacksAtStart}" +
                ", layer-readback=+${NativeSmoke.layerReadbacks(host) - gestureLayersAtStart}, композитов=+$composites")
        }
        refreshEditCursor(x, y)
        requestEditOverlay()
        return true
    }

    // --- Спринт 30: деформация пикселей активного слоя ---------------------------------------

    /**
     * Снять пиксели активного слоя при первом изменении.
     *
     * Читается ровно один слой, а не документ: это и есть разделение «оверлей + базовый кадр»
     * против «полный readback на каждое движение мыши».
     */
    // Одна сессия на слой и кадр. Пиксели меняются только в последовательной очереди worker.
    private class EditSource(var overscan: LayerDeform.Overscan?) {
        var rgba: ByteArray? = null
        var image: BufferedImage? = null

        /**
         * Спринт 33: состояние ключа, которому соответствуют [rgba]/[image].
         *
         * Дельта жеста — это `next ∘ previous⁻¹`, и `previous` обязан описывать **пиксели**, а не
         * текущий ключ кадра. Раньше базой служил `scene.transform` на начало жеста: если прошлое
         * запекание ещё не приземлилось (или коммит Transform уже записан, а пиксели — нет),
         * предыдущий масштаб применялся второй раз, и слой «прыгал» после Mesh/Warp.
         * Поля пишутся на рабочем потоке вместе с пикселями и читаются на EDT — отсюда `@Volatile`.
         */
        @Volatile var baseTransform: TransformState = TransformState.IDENTITY
        @Volatile var baseGrid: DeformGrid? = null
    }
    private var editSource: EditSource? = null

    /**
     * Спринт 33: пиксели активного слоя, ушедшие за его рамку (в координатах холста).
     *
     * Раньше `bakeDeform` обрезал результат по рамке слоя: всё, что уехало за границу холста
     * или за пределы слоя, исчезало безвозвратно (и `Undo` вернуть это не мог). Теперь буфер
     * живёт здесь, рисуется поверх кадра оверлеем и сохраняется вместе с проектом.
     */
    private var deformOverscan: LayerDeform.Overscan? = null

    /** Кэш картинки оверскана: RGBA→ARGB не должно считаться на каждую перерисовку. */
    private var overscanImageSource: LayerDeform.Overscan? = null
    private var overscanImageCache: BufferedImage? = null

    /**
     * Спринт 34: авто-сетка активного слоя по его альфе (порт мобильного VibeToon).
     *
     * Считается один раз на снятие пикселей (в рабочем потоке) и отдаётся сцене правки, пока
     * у кадра нет своего ключа `MESH`/`WARP`: пользователь сразу видит сетку по содержимому,
     * а не шаблон 3×3 на весь холст.
     */
    @Volatile private var autoGridMesh: DeformGrid? = null
    @Volatile private var autoGridWarp: DeformGrid? = null

    /** Авто-сетка для [kind] (EDT): `null` — слой пуст, берётся шаблон. */
    internal fun autoGridFor(kind: KeyKind): DeformGrid? =
        if (kind == KeyKind.WARP) autoGridWarp else autoGridMesh

    private var gridEpoch = 0L
    private var gridLayer = -1
    private var gridFrame = -1

    // Resolve geometry before the first press without hiding the layer or reading GPU pixels.
    private fun prepareAutoGrid() {
        val epoch = ++gridEpoch
        if (editTool != EditTool.MESH && editTool != EditTool.WARP) return
        val layer = inputPreviewLayer(latestLayerPanel) ?: return
        val model = session ?: return
        val index = latestTimelineSnapshot?.activeIndex ?: 0
        gridLayer = layer.id
        gridFrame = index
        autoGridMesh = null
        autoGridWarp = null
        val frame = if (compositeSession) {
            LayerDeform.CanvasFrame(activeCanvasWidth, activeCanvasHeight, layer.x, layer.y)
        } else LayerDeform.CanvasFrame(layer.width, layer.height, 0, 0)
        worker.execute {
            val pixels = model.layerPixelsForFrame(layer.id, index) ?: return@execute
            val bounds = DeformAutoGrid.alphaBounds(layer.width, layer.height, pixels)
            val outside = model.overscanFor(layer.id)?.let {
                DeformAutoGrid.alphaBounds(it.width, it.height, it.rgba)?.apply {
                    translate(it.left - frame.offsetX, it.top - frame.offsetY)
                }
            }
            val content = if (bounds != null && outside != null) bounds.union(outside)
                else bounds ?: outside ?: return@execute
            val mesh = DeformAutoGrid.fitted(frame, content, KeyKind.MESH)
            val warp = DeformAutoGrid.fitted(frame, content, KeyKind.WARP)
            SwingUtilities.invokeLater {
                if (epoch != gridEpoch || closed || failed || session !== model) return@invokeLater
                autoGridMesh = mesh
                autoGridWarp = warp
                requestEditOverlay()
            }
        }
    }

    private fun refreshDeformSource() {
        val layer = inputPreviewLayer(latestLayerPanel)
        if (layer == null) {
            // Раньше здесь был молчаливый `?: return`: инструмент «работал», а источник не снимался,
            // и в журнале не было ни одной строки — понять причину было невозможно.
            VtLog.w(
                "deform",
                "skip: source-panel (слоёв=${latestLayerPanel.layers.size}, " +
                    "selecting=${latestLayerPanel.selecting}, unavailable=${latestLayerPanel.unavailable}, " +
                    "selected=${latestLayerPanel.selectedIndex})",
            )
            return
        }
        val frameIndex = latestTimelineSnapshot?.activeIndex ?: 0
        if (layer.id == deformLayerId && editSource != null && deformSourceFrame == frameIndex) return
        // Другой слой — другой оверскан: чужой буфер на холсте выглядел бы «призраком».
        // Свой буфер приходит из модели проекта: он переживает переоткрытие документа.
        if (layer.id != deformLayerId) setOverscan(session?.overscanFor(layer.id))
        val source = EditSource(deformOverscan)
        // База дельты ставится в момент, когда пиксели **пришли** (см. ниже): только тогда
        // `baseTransform`/`baseGrid` описывают ровно то, что лежит в слое.
        editSource = source
        deformLayerId = layer.id
        deformSourceFrame = frameIndex
        deformLayerWidth = layer.width
        deformLayerHeight = layer.height
        // Рамка слоя в холсте: та же геометрия, что у композита (смещение и размер холста).
        deformLayerOffsetX = if (compositeSession) layer.x else 0
        deformLayerOffsetY = if (compositeSession) layer.y else 0
        deformCanvasWidth = if (compositeSession) activeCanvasWidth else layer.width
        deformCanvasHeight = if (compositeSession) activeCanvasHeight else layer.height
        deformSource = null
        deformSourcePreview = null
        // Пока новый источник не снят, показывать нечего: слой остаётся в композите.
        clearDeformPreview()
        worker.execute {
            val expected = layer.width.toLong() * layer.height * 4L
            val read = runCatching { NativeSmoke.readLayerPixels(host, layer.id) }
            val picked = read.getOrNull()
            if (picked == null || picked.size.toLong() != expected) {
                VtLog.w(
                    "deform",
                    "skip: source-read (слой ${layer.id}, ${picked?.size ?: -1} из $expected байт): " +
                        (read.exceptionOrNull()?.message ?: "размер не совпал с LayerInfo"),
                )
                SwingUtilities.invokeLater { if (editSource === source) editSource = null }
                return@execute
            }
            val image = LayerDeform.imageOf(picked, layer.width, layer.height)
            // Спринт 34: авто-сетка Mesh/Warp по альфе слоя (порт мобильного VibeToon).
            source.rgba = picked
            source.image = image
            val scaled = overlayScaled(image, DEFORM_SOURCE_MAX_WIDTH)
            SwingUtilities.invokeLater {
                if (closed || failed) return@invokeLater
                if (editSource !== source) return@invokeLater
                deformSource = image
                deformSourcePreview = scaled
                // Пиксели пришли: именно это состояние ключа они и содержат.
                currentEditScene()?.let { scene ->
                    source.baseTransform = scene.transform
                    source.baseGrid = scene.grid
                }
                deformPreviewImage = null
                if (editDragging) updateDeformPreview(editLiveTransform, editLiveGrid)
                requestEditOverlay()
                VtLog.i(
                    "deform",
                    "источник превью: слой ${layer.id} ${layer.width}×${layer.height} " +
                        "в холсте ${deformFrame().width}×${deformFrame().height} " +
                        "@ (${deformFrame().offsetX},${deformFrame().offsetY})",
                )
                // Слой исключается из композита **после** того, как источник снят: до этого
                // оверлею нечего рисовать вместо него, и слой обязан остаться в кадре.
                if (editTool != null && deformHiddenLayerId != layer.id) {
                    deformHiddenLayerId = layer.id
                    reapplySceneForDeform("правка слоя ${layer.id}: оверлей берёт пиксели на себя")
                }
            }
        }
    }

    /**
     * Единая транзакция выхода из Transform / Mesh / Warp (Blender: viewport override teardown).
     *
     * Порядок зафиксирован и одинаков для всех точек выхода (кнопка инструмента, смена кадра,
     * Ctrl+Z, новый документ): `deformHiddenLayerId = -1` -> `reapplySceneForDeform` ->
     * `refreshComposite`. Композит заказывает кадр **со вернувшимся слоем**, и только после кадра
     * возвращается прямой present; обратный порядок даёт первый Present из кадра, в котором слой
     * ещё исключён, — «слой пропадает на кадр».
     */
    private fun handDeformLayerBackToComposite(path: String, rebindPresent: Boolean) {
        editComposeRetry.stop()
        gestureStartedAtNanos = 0L
        editSource = null
        deformSource = null
        deformSourcePreview = null
        // Копия базового кадра принадлежала режиму правки: после выхода кадр рисует present.
        editBaseImage = null
        clearDeformPreview()
        deformPrevTransform = TransformState.IDENTITY
        deformPrevGrid = null
        deformPrevPivot = null
        gridEpoch++
        autoGridMesh = null
        autoGridWarp = null
        val restoreLayer = deformHiddenLayerId
        deformHiddenLayerId = -1
        overlayEpoch++
        overlayRequestedAt = 0L
        val rebuild = EditModePolicy.needsCompositeOnExit(restoreLayer, rebindPresent)
        if (gpuOverlayAvailable && presentAllowed && !closed) worker.execute {
            if (closed || failed || host == 0L) return@execute
            runCatching { NativeSmoke.setEditOverlay(host, null, 0, 0, rebindPresent && !rebuild && presentMode) }
                .onFailure { VtLog.w("edit", "сброс оверлея: ${it.message}") }
        }
        if (restoreLayer >= 0) {
            reapplySceneForDeform("$path: слой $restoreLayer вернулся в композит")
        }
        if (!rebuild) {
            VtLog.i("edit", "$path: слой не исключался или документ закрыт, композит не запрошен")
            return
        }
        presentRetryAt = 0L
        refreshComposite("выход из режима правки")
    }

    /**
     * Спринт 33: положить буфер пикселей за рамкой слоя.
     *
     * Используется тремя путями: запекание жеста, `Undo`/`Redo` (вернуть то, что было до/после)
     * и открытие проекта (буфер приходит из файла). Рисование подхватывает его в `paintPreview`.
     */
    internal fun setOverscan(overscan: LayerDeform.Overscan?) {
        deformOverscan = overscan?.takeUnless { it.isEmpty }
        overscanImageSource = null
        overscanImageCache = null
        if (editTool != null) requestEditOverlay()
    }

    /** Текущий буфер пикселей за рамкой слоя (для сохранения проекта и тестов). */
    internal fun overscan(): LayerDeform.Overscan? = deformOverscan

    private var previewEpoch = 0L

    private fun clearDeformPreview() {
        previewEpoch++
        deformPreviewRequest.set(null)
        deformPreviewImage = null
        lastDeformMillis = 0f
    }

    /** Опорная точка для матрицы: выбранная в панели либо центр холста. */
    private fun deformPivot(canvasW: Int, canvasH: Int): ImagePoint =
        currentEditScene()?.bounds?.center ?: ImagePoint(canvasW * 0.5f, canvasH * 0.5f)

    /**
     * Живое превью: пересчёт **маленького** буфера по уже снятому источнику.
     *
     * Полный кадр при этом не трогается вовсе — ни композиции, ни readback, ни блокировки EDT
     * дольше нескольких миллисекунд.
     */
    /**
     * Запрос живого превью жеста: считается **не на EDT** (спринт 32.1).
     *
     * `LayerDeform.previewDelta` кладёт слой в буфер холста (`canvasOf`) и растеризует его —
     * на 4K-слое это десятки миллисекунд. Движение мыши приходит каждые ~8 мс, поэтому расчёт
     * на EDT превращал активный Transform/Mesh/Warp в «полное зависание» окна: очередь событий
     * не успевала разбираться, а изменения применялись рывком после отпускания.
     *
     * Теперь EDT только складывает последний запрос (побеждает последний — как коалесинг
     * превью в Krita/OpenToonz), а рабочий поток считает кадр и просит перерисовку.
     */
    private fun updateDeformPreview(transform: TransformState, grid: DeformGrid?) {
        val source = deformSource ?: return requestEditOverlay()
        val gridChanged = grid != null && grid != deformPrevGrid
        val identityMatrix = transform == deformPrevTransform
        val frame = gestureFrame ?: deformFrame()
        if (identityMatrix && !gridChanged) {
            // Жест вернулся в исходную точку: превью сбрасывается, слой рисуется из `deformSource`
            // по своей рамке (см. [paintDeformLayerFallback]) — без копии холста на каждое движение.
            clearDeformPreview()
            requestEditOverlay()
            return
        }
        val pivot = deformPrevPivot ?: deformPivot(frame.width, frame.height)
        // Превью и запекание — один и тот же вызов: та же опорная точка, та же рамка холста,
        // та же дельта. Разойтись они теперь не могут.
        deformPreviewRequest.set(
            DeformPreviewRequest(
                source = source,
                overscan = deformOverscan,
                previous = deformPrevTransform,
                previousGrid = deformPrevGrid,
                next = transform,
                nextGrid = grid,
                pivot = pivot,
                frame = frame,
                epoch = previewEpoch,
                requestedAt = System.nanoTime(),
            ),
        )
        scheduleDeformPreview()
    }

    /** Один запрос превью: pending-снимок и признак «расчёт уже идёт» (последний побеждает). */
    private data class DeformPreviewRequest(
        val source: BufferedImage,
        val overscan: LayerDeform.Overscan?,
        val previous: TransformState,
        val previousGrid: DeformGrid?,
        val next: TransformState,
        val nextGrid: DeformGrid?,
        val pivot: ImagePoint,
        val frame: LayerDeform.CanvasFrame,
        val epoch: Long,
        val requestedAt: Long,
    )

    private val deformPreviewRequest = java.util.concurrent.atomic.AtomicReference<DeformPreviewRequest?>(null)
    private val deformPreviewBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Рабочий поток: считает самый свежий запрос превью; промежуточные кадры не нужны. */
    private fun scheduleDeformPreview() {
        if (!deformPreviewBusy.compareAndSet(false, true)) return
        try {
            worker.execute {
                try {
                    // Один расчёт за задачу, чтобы не вытеснять Present и commit из очереди.
                    deformPreviewRequest.getAndSet(null)?.let { request ->
                        val image = runCatching {
                            LayerDeform.previewDelta(
                                source = request.source,
                                previous = request.previous,
                                next = request.next,
                                previousGrid = request.previousGrid,
                                nextGrid = request.nextGrid,
                                pivot = request.pivot,
                                frame = request.frame,
                                previousOverscan = request.overscan,
                                maxWidth = LayerDeform.PREVIEW_MAX_WIDTH,
                            )
                        }.getOrNull()
                        val millis = (System.nanoTime() - request.requestedAt) / 1_000_000f
                        SwingUtilities.invokeLater {
                            if (closed || failed) return@invokeLater
                            if (request.epoch != previewEpoch || request.source !== deformSource) return@invokeLater
                            deformPreviewImage = image
                            lastDeformMillis = millis
                            requestEditOverlay()
                        }
                    }
                } finally {
                    deformPreviewBusy.set(false)
                    // Запрос мог прийти между `getAndSet(null)` и сбросом флага.
                    if (deformPreviewRequest.get() != null) scheduleDeformPreview()
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            deformPreviewBusy.set(false)
        }
    }

    /**
     * Рабочий поток: копия изображения, уменьшенная под AWT-слой ([maxWidth], без апскейла).
     *
     * Нужна, чтобы `paintPreview`/`paintDeformLayerFallback` на каждую перерисовку делали блит
     * маленькой картинки, а не масштабировали 4K-буфер в Java2D (это и держало EDT занятым).
     */
    private fun overlayScaled(image: BufferedImage?, maxWidth: Int): BufferedImage? {
        if (image == null) return null
        val width = image.width.coerceIn(1, maxWidth)
        if (width >= image.width) return image
        val height = (image.height.toLong() * width / image.width).toInt().coerceAtLeast(1)
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            g.drawImage(image, 0, 0, width, height, null)
        } finally {
            g.dispose()
        }
        return out
    }

    /** Рамка слоя в холсте для деформации (смещение и размер холста). */
    private fun deformFrame(): LayerDeform.CanvasFrame {
        val canvasW = deformCanvasWidth.takeIf { it > 0 } ?: deformLayerWidth
        val canvasH = deformCanvasHeight.takeIf { it > 0 } ?: deformLayerHeight
        return LayerDeform.CanvasFrame(canvasW, canvasH, deformLayerOffsetX, deformLayerOffsetY)
    }

    /**
     * Direct-буфер для `replaceLayerChecked` (см. [deformReplaceBuffer]).
     * Копирование `ByteArray` в прямой буфер стоит одну memcpy и не аллоцирует на каждый жест.
     */
    private fun deformPixelsBuffer(bytes: ByteArray): ByteBuffer {
        var buffer = deformReplaceBuffer
        if (buffer == null || buffer.capacity() < bytes.size) {
            buffer = ByteBuffer.allocateDirect(bytes.size)
            deformReplaceBuffer = buffer
        }
        buffer.clear()
        buffer.put(bytes)
        buffer.flip()
        return buffer
    }

    /**
     * Запекание деформации в активный слой (рабочий поток).
     *
     * Ключи уже записаны в историю UI; здесь пиксели слоя реально меняются: слой читается, к нему
     * применяется матрица/сетка и результат уходит обратно в натив. `before`/`after` возвращаются
     * в вызывающий код — без них `Ctrl+Z` вернул бы ключ, но не картинку.
     */
    internal fun bakeDeform(
        previousTransform: TransformState,
        nextTransform: TransformState,
        previousGrid: DeformGrid?,
        nextGrid: DeformGrid?,
        keys: EditableSessionModel.KeyChange,
    ) {
        check(SwingUtilities.isEventDispatchThread())
        val layerId = deformLayerId
        val width = deformLayerWidth
        val height = deformLayerHeight
        if (layerId < 0 || width <= 0 || height <= 0) {
            VtLog.w("deform", "skip: layer-unknown (id=$layerId, ${width}×$height) — запекание не начато")
            return
        }
        val deltaGrid = LayerDeform.deltaGrid(previousGrid, nextGrid)
        if (previousTransform == nextTransform && deltaGrid == null) {
            VtLog.i("deform", "skip: no-delta — жест не изменил ключ")
            return
        }
        val startedAt = System.nanoTime()
        val frame = gestureFrame ?: deformFrame()
        val pivot = deformPrevPivot ?: deformPivot(frame.width, frame.height)
        val source = editSource ?: return
        submitDeform("запекание слоя $layerId") {
            run {
                val expected = width.toLong() * height * 4L
                val readbacksBefore = runCatching { NativeSmoke.layerReadbacks(host) }.getOrDefault(0L)
                val readStart = System.nanoTime()
                val overscanBefore = source.overscan
                val before = source.rgba
                val sourceImage = source.image
                if (sourceImage == null || before == null || before.size.toLong() != expected) {
                    VtLog.w("deform", "skip: нет пикселей слоя $layerId для запекания")
                    return@run
                }
                val readMs = (System.nanoTime() - readStart) / 1_000_000.0
                val bakeStart = System.nanoTime()
                val baked = runCatching {
                    LayerDeform.bakeDeltaWithOverscan(
                        source = sourceImage,
                        previous = previousTransform,
                        next = nextTransform,
                        previousGrid = previousGrid,
                        nextGrid = nextGrid,
                        pivot = pivot,
                        frame = frame,
                        previousOverscan = overscanBefore,
                    )
                }.getOrNull()
                val bakedImage = baked?.layer
                val bakeMs = (System.nanoTime() - bakeStart) / 1_000_000.0
                val after = bakedImage?.let { LayerDeform.rgbaOf(it) }
                if (after == null) {
                    VtLog.w("deform", "skip: raster — растеризация дельты не удалась")
                    return@run
                }
                if (after.contentEquals(before)) {
                    VtLog.i("deform", "skip: no-visual-change — дельта не изменила ни одного пикселя")
                }
                val result = replaceLayerBytes(layerId, width, height, after)
                // 0 — успех, -3 — идёт штрих, -1 — слой не загружен, -99 — ошибка/исключение.
                if (result != 0) {
                    VtLog.w(
                        "deform",
                        "skip: replace=$result (0=успех, -3=идёт штрих, -1=слой не загружен, -99=ошибка): " +
                            "слой $layerId ${width}×$height",
                    )
                    return@run
                }
                val millis = (System.nanoTime() - startedAt) / 1_000_000f
                val moved = deltaGrid?.let { LayerDeform.movedNodes(it) } ?: 0
                VtLog.i(
                    "deform",
                    "запеклось в слой $layerId: ${width}×$height, узлов сдвинуто=$moved, " +
                        "опора=(${pivot.x.roundToInt()},${pivot.y.roundToInt()}), %.1f мс".format(millis) +
                        // Спринт 32.2: из чего складывается жест — чтение слоя, растеризация, upload.
                        ", чтение=%.1f мс, растеризация=%.1f мс, readback-слоёв=+%d".format(
                            readMs,
                            bakeMs,
                            runCatching { NativeSmoke.layerReadbacks(host) }.getOrDefault(readbacksBefore) -
                                readbacksBefore,
                        ),
                )
                val snapshotBefore = LayerDeform.LayerPixelSnapshot(layerId, width, height, before)
                val snapshotAfter = LayerDeform.LayerPixelSnapshot(layerId, width, height, after)
                val overscanAfter = baked?.overscan?.takeUnless { it.isEmpty }
                session?.recordDeformation(keys, LayerDeform.BakeResult(
                    snapshotBefore, snapshotAfter, overscanBefore, overscanAfter,
                ))
                publishStrokeAvailability()
                // Копия под AWT-слой считается здесь же, на рабочем потоке: на EDT масштабировать
                // 4K-слой нельзя — это тот самый кадр «зависания».
                source.overscan = overscanAfter
                source.rgba = after
                source.image = bakedImage
                // Пиксели и база дельты меняются в одном месте и в одном потоке: следующий жест
                // увидит ровно то состояние, которое лежит в слое (без «скачка 1:1»).
                source.baseTransform = nextTransform
                source.baseGrid = nextGrid
                val bakedScaled = overlayScaled(bakedImage, DEFORM_SOURCE_MAX_WIDTH)
                SwingUtilities.invokeLater {
                    if (closed || failed) return@invokeLater
                    if (editSource === source) {
                        // Спринт 33: пиксели за рамкой слоя живут вместе с пикселями слоя
                        // и уходят в проект (см. `EditableSessionModel.saveProject`).
                        setOverscan(overscanAfter)
                        deformSource = bakedImage
                        deformSourcePreview = bakedScaled
                        if (!editDragging) {
                            // Запечённое состояние — новая база и для превью, и для оверлея.
                            deformPrevTransform = nextTransform
                            deformPrevGrid = nextGrid
                            clearDeformPreview()
                        } else {
                            updateDeformPreview(editLiveTransform, editLiveGrid)
                        }
                        requestEditOverlay()
                    }
                }
            }
        }
    }

    /**
     * Рабочий поток: барьер активного штриха перед изменением слоя вне штриха.
     *
     * Натив отвечает `-3` («идёт штрих») на замену пикселей и `false` с текстом «Stale texture
     * generation or active stroke» на `restoreLayerStrokePatch`. Оба отказа приходят, когда штрих
     * ещё не закрыт: перо отпущено, но кадр/патч не завершены, или событие отпускания потерялось.
     * Барьер (Krita `KisImageBarrierLock`) фиксирует такой штрих — его пиксели и патч остаются в
     * истории, а `strokeActive_` снимается, поэтому undo и деформация не ждут таймер повтора.
     */
    private fun strokeBarrier(reason: String): Boolean {
        if (host == 0L) return false
        val free = runCatching { NativeSmoke.flushStrokeBarrier(host) }.getOrElse {
            VtLog.w("history", "барьер штриха ($reason): вызов не удался — ${diagnosticText(it.message)}")
            false
        }
        if (!free) VtLog.w("history", "барьер штриха ($reason): штрих всё ещё активен")
        return free
    }

    /**
     * Замена пикселей слоя в нативе: **прямой** буфер и один повтор при `-1`.
     *
     * `-1` — `uploadLayer` не смог обновить текстуру (например, слой только что перезагружался
     * после смены кадра). Повтор безопасен: пиксели те же, размер тот же.
     * Возврат: `0` — успех, `-3` — идёт штрих, `-1` — слой не загружен, `-99` — ошибка/исключение.
     */
    private fun replaceLayerBytes(layerId: Int, width: Int, height: Int, bytes: ByteArray): Int {
        fun attempt(): Pair<Int, String?> {
            val call = runCatching {
                NativeSmoke.replaceLayerChecked(
                    host,
                    layerId,
                    width,
                    height,
                    deformPixelsBuffer(bytes),
                )
            }
            return call.getOrDefault(-99) to call.exceptionOrNull()?.message
        }
        var last = attempt()
        if (last.first == -1) {
            VtLog.w("deform", "replace=-1 (слой $layerId): повтор после перезагрузки текстуры")
            last = attempt()
        }
        // Оба вызова на одном render worker. Сон здесь блокировал и ввод, и вывод.
        if (last.first == -3 && strokeBarrier("замена пикселей слоя $layerId")) {
            VtLog.i("deform", "replace=-3 (слой $layerId): повтор после барьера")
            last = attempt()
        }
        if (last.first == 0) {
            noteLayerPixelsReplaced(layerId, width, height, bytes)
        } else if (last.second != null) {
            VtLog.w("deform", "replace=${last.first}: ${last.second}")
        }
        return last.first
    }

    /**
     * Worker: после полной замены пикселей слоя натив, кэш превью и модель обязаны знать одно и то же.
     *
     * Здесь закрыта причина падения `Ctrl+Z` в sprint32: `replaceLayerChecked` выдаёт слою **новое
     * поколение текстуры**, а `uploadedLayerGenerations` оставался со старым. Штриховая отмена
     * присылала старое поколение, натив отвечал «Stale texture generation or active stroke»,
     * исключение превращалось в `Stroke history failed` и мёртвое превью («Layer preview
     * unavailable»). Заодно модель получает те же пиксели — иначе ближайший `syncSessionToHost`
     * вернул бы на GPU изображение «до деформации».
     */
    private fun noteLayerPixelsReplaced(layerId: Int, width: Int, height: Int, bytes: ByteArray) {
        invalidatePlaybackCache()
        val generation = runCatching { NativeSmoke.layerGeneration(host, layerId) }.getOrDefault(0L)
        if (generation > 0L) uploadedLayerGenerations[layerId] = generation
        else uploadedLayerGenerations.remove(layerId)
        uploadedCelBuffers.remove(layerId)
        val model = session
        val synced = model?.replaceActiveLayerPixels(layerId, bytes.copyOf()) ?: false
        // Stroke patches contain CPU bytes. Restore them against the refreshed GPU generation.
        VtLog.i("deform", "слой $layerId ${width}×$height: поколение=$generation, модель=$synced")
    }

    /**
     * Задача, которая держит «пиксели ещё в работе» до самого конца.
     *
     * Счётчик `deformPending` блокирует `Ctrl+Z` (см. [historyReady]), поэтому он обязан
     * уменьшаться в любом исходе: успех, отказ натива и даже отказ очереди после закрытия окна.
     */
    private fun submitDeform(what: String, block: () -> Unit) {
        deformPending.incrementAndGet()
        try {
            worker.execute {
                try {
                    block()
                } finally {
                    deformPending.decrementAndGet()
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            deformPending.decrementAndGet()
            VtLog.w("deform", "задача «$what» отклонена: рабочий поток остановлен, счётчик ожидания сброшен")
        }
    }

    private fun restoreDeformation(
        model: EditableSessionModel, action: EditableSessionModel.EditAction.Deformation,
        redo: Boolean, switchedFrame: Boolean,
    ) {
        val snapshot = action.pixels?.let { if (redo) it.after else it.before }
        if (snapshot != null) {
            if (switchedFrame || replaceLayerBytes(snapshot.layerId, snapshot.width, snapshot.height, snapshot.rgba) != 0) {
                syncSessionToHost(model, reloadAllTextures = true)
            } else {
                applySceneConfiguration(model)
            }
        }
        SwingUtilities.invokeLater {
            if (closed || failed || session !== model) return@invokeLater
            onEditRestored?.invoke(if (redo) action.keys.after else action.keys.before)
            if (snapshot != null) {
                setOverscan(if (redo) action.pixels?.overscanAfter else action.pixels?.overscanBefore)
                resetEditSourceAfterHistory()
                refreshComposite("откат пикселей слоя ${snapshot.layerId}")
            }
        }
    }

    private fun resetEditSourceAfterHistory() {
        prepareAutoGrid()
        editSource = null
        deformSource = null
        deformSourcePreview = null
        clearDeformPreview()
        if (editTool != null && deformHiddenLayerId >= 0) refreshDeformSource()
    }

    /**
     * Курсор холста по политике инструмента (sprint 26).
     *
     * Кисти/ластик/смадж оставляют системный курсор скрытым: точный диаметр в пикселях холста
     * рисует D3D-прицел. Остальные инструменты (пипетка, панорама, зум) получают собственный
     * читаемый курсор — раньше у них не было ни прицела, ни стрелки, и курсор просто исчезал.
     * Кэш курсоров держит готовые картинки: смена инструмента не создаёт новые на каждое
     * движение пера, а DPI и зум учитываются в размере.
     */
    private fun refreshCanvasCursor() {
        val activeTool = editTool
        if (activeTool != null) {
            canvas.cursor = EditCursorPolicy.cursorFor(activeTool, editHoverTarget, cameraZoom, toolCursorDpiScale)
            return
        }
        val spec = ToolCursorPolicy.specFor(
            tool = studioTool,
            brushDiameterPx = brushDiameterForRadius(brushRadius),
            zoom = cameraZoom,
            dpiScale = toolCursorDpiScale,
        )
        canvas.cursor = ToolCursors.cursorFor(spec)
    }



    /** Colour/opacity/alpha-lock for the next stroke; applied on the render thread before paintBegin. */
    internal fun setPaintStyle(color: StudioColor, opacity: Float, alphaLock: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        if (!color.redFloat.isFinite() || !color.greenFloat.isFinite() || !color.blueFloat.isFinite() || !opacity.isFinite()) return
        paintStyle = PaintStyle(
            color.redFloat.coerceIn(0f, 1f),
            color.greenFloat.coerceIn(0f, 1f),
            color.blueFloat.coerceIn(0f, 1f),
            opacity.coerceIn(0.01f, 1f),
            alphaLock,
        )
    }

    /** Brush size in layer pixels (diameter); the stroke pipeline receives a radius. */
    internal fun setBrushDiameter(diameter: Float) {
        check(SwingUtilities.isEventDispatchThread())
        val changed = brushRadius != brushRadiusForDiameter(diameter)
        brushRadius = brushRadiusForDiameter(diameter)
        canvas.repaint()
        // Новый размер должен быть виден: прицел появляется даже если мышь уже не двигалась.
        if (changed) showBrushSizePreview()
    }

    /** Timeline playback is independent from the triangle-demo animation flag. */
    internal fun setTimelinePlaybackActive(value: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        if (timelinePlaybackActive == value) return
        timelinePlaybackActive = value
        if (value) {
            cancelMouseStroke()
            canvas.repaint()
        } else {
            // Пауза: кэш понижённого разрешения больше не нужен, кадр пересобирается в 100 %.
            worker.execute { playFrameCache.invalidateAll() }
            invalidateFrame()
        }
    }

    /** Live document canvas size, or null while no interactive session exists. */
    internal fun canvasSize(): Pair<Int, Int>? =
        if (isInteractiveSession && activeCanvasWidth > 0 && activeCanvasHeight > 0) {
            activeCanvasWidth to activeCanvasHeight
        } else null

    /** Интерполяция между сэмплами пера: Off / Soft / Strong (эталон VibeToon_app). */
    internal fun setStrokeInterpolation(mode: StrokeInterpolation) {
        check(SwingUtilities.isEventDispatchThread())
        strokeEngine.interpolation = mode
        publishStrokeInputPlan()
    }

    /** Жёсткость края оттиска 0..1: мягкая кисть или резкий маркер. */
    /**
     * Отклик на нажим пера. Повторяет ту же арифметику, что и [PressureSettings]: кривая
     * на давление, затем влияние на размер/непрозрачность.
     */
    internal fun setPressureResponse(settings: PressureSettings) {
        val clean = settings.sanitized()
        pressureSettings = clean
        val handle = host
        if (handle == 0L) return
        worker.execute {
            runCatching { NativeSmoke.setPressureResponse(handle, clean.gamma, clean.sizeInfluence, clean.alphaInfluence) }
                .onFailure { VtLog.w("render", "нажим пера: настройки не применены (${it.message})") }
        }
    }

    private var pressureSettings = PressureSettings()

    /** Применяется сразу после создания хоста (в т.ч. после восстановления устройства). */
    private fun applyPressureResponse(handle: Long) {
        val clean = pressureSettings.sanitized()
        runCatching { NativeSmoke.setPressureResponse(handle, clean.gamma, clean.sizeInfluence, clean.alphaInfluence) }
            .onFailure { VtLog.w("render", "нажим пера: настройки не применены при старте (${it.message})") }
    }

    internal fun setBrushHardness(hardness: Float) {
        check(SwingUtilities.isEventDispatchThread())
        if (hardness.isFinite()) brushHardness = hardness.coerceIn(0f, 1f)
    }

    /** Смоук: сила, длина переноса, spacing и влияние давления (со следующего штриха). */
    internal fun setSmudgeParams(settings: SmudgeSettings) {
        check(SwingUtilities.isEventDispatchThread())
        smudgeSettings = settings.sanitized()
    }

    /**
     * Диагностика критерия приёмки: за штрих нативный хост не должен читать слой с GPU.
     * Нарушение пишется в лог один раз на штрих — по нему видно регрессию сразу.
     */
    private fun checkStrokeReadbacks(handle: Long) {
        if (handle == 0L) return
        val count = runCatching { NativeSmoke.strokeReadbacks(handle) }.getOrDefault(0L)
        if (count > lastStrokeReadbackCount) {
            strokeReadbackViolations++
            VtLog.w("stroke", "штрих прочитал пиксели слоя с GPU: readback=${count - lastStrokeReadbackCount} " +
                "(нарушений=${strokeReadbackViolations}) — горячий путь должен обходиться без чтения")
        }
        lastStrokeReadbackCount = count
    }

    /** Сколько штрихов прочитали слой с GPU: для отчёта и smoke-проверок. */
    internal fun strokeReadbackViolationCount(): Int = strokeReadbackViolations

    /** Taper: сужение мазка на входе и выходе. Применяется со следующего сэмпла. */
    internal fun setStrokeTaper(taper: StrokeTaper) {
        check(SwingUtilities.isEventDispatchThread())
        strokeEngine.taper = taper
        publishStrokeInputPlan()
    }

    /** Forward-only stroke stabilizer; committed stamps are never altered retroactively. */
    internal fun setStabilizer(enabled: Boolean, strength: Float) {
        check(SwingUtilities.isEventDispatchThread())
        stabilizerEnabled = enabled
        if (strength.isFinite()) stabilizerStrength = strength.coerceIn(0f, 1f)
        // Off обязан быть честным: ни состояния EMA, ни разгона с прошлого штриха.
        if (!enabled) stabilizer.reset()
        publishStrokeInputPlan()
    }

    /**
     * Бюджет входной цепочки штриха: перо → EMA → дуги → хвост Taper → [StrokeInputPipeline].
     *
     * Разложение печатается в журнал при каждом изменении настроек, поэтому «Off» проверяется
     * по логу, а не на ощупь: в режиме Off вклад EMA равен нулю, а если запаздывание всё-таки
     * есть, в строке видно его источник (дуги пресета или придержанный хвост Taper).
     */
    private fun currentStrokeInputPlan(): StrokeInputPlan = StrokeInputSmoothing.resolve(
        stabilizerEnabled,
        stabilizerStrength,
        strokeEngine.interpolation,
        strokeEngine.taper,
    )

    /**
     * Публикация режима входной цепочки: **по смене режима**, а не по каждому вызову сеттера.
     *
     * Почему так. Раньше сравнивался сам [StrokeInputPlan] (в нём `Float`-поля), и стоило
     * силе сглаживания дрогнуть на тысячную — план считался другим, а строка
     * `[input] ввод: ...` уходила в журнал прямо из EDT. На быстром пере и при перетаскивании
     * окна это давало запись каждые 4–6 мс: лишняя работа на UI-потоке плюс запись на диск
     * во время рисования. Теперь ключ — округлённое описание режима ([StrokeInputPlan.describe]
     * печатает проценты и пиксели целыми), поэтому «дрожание» настроек ничего не пишет, а
     * смена режима (raw ⇄ EMA ⇄ дуги ⇄ хвост) видна в логе сразу.
     *
     * Частые смены (протяжка слайдера) ограничены интервалом [InputPlanLogThrottle];
     * отложенная строка досылается один раз в начале следующего штриха, чтобы в журнале
     * остался именно тот режим, с которым рисовали.
     */
    private fun publishStrokeInputPlan() {
        val plan = currentStrokeInputPlan()
        lastStrokeInputPlan = plan
        val key = plan.describe()
        if (inputPlanLogThrottle.submit(key, System.nanoTime())) VtLog.i("input", key)
    }

    /** Досылает отложенную строку режима: раз в штрих, а не на каждый сэмпл пера. */
    private fun flushStrokeInputPlanLog() {
        val pending = inputPlanLogThrottle.takePending(System.nanoTime()) ?: return
        VtLog.i("input", pending)
    }

    /** Работает ли EMA прямо сейчас: включён и сила выше порога. */
    private fun stabilizerActive(): Boolean =
        stabilizerEnabled && stabilizerStrength.isFinite() &&
            stabilizerStrength > StrokeInputSmoothing.MIN_STRENGTH

    /** Последний опубликованный бюджет ввода (диагностика и проверки пайплайна). */
    internal fun strokeInputPlan(): StrokeInputPlan = lastStrokeInputPlan ?: currentStrokeInputPlan()

    private var lastStrokeInputPlan: StrokeInputPlan? = null

    /** Троттлинг журнала режима ввода: строка пишется по смене режима, а не на каждый сэмпл. */
    private val inputPlanLogThrottle = InputPlanLogThrottle()

    /** Выдаёт готовые сэмплы движка в очередь: первый получает [firstPhase], остальные — MOVE. */
    private fun drainStrokeEngine(firstPhase: PenPhase): Boolean {
        var i = 0
        var phase = firstPhase
        while (i < strokeEngine.count) {
            val x = strokeEngine.samples[i]
            val y = strokeEngine.samples[i + 1]
            val pressure = strokeEngine.samples[i + 2]
            val radius = strokeEngine.samples[i + 3]
            i += StrokeEngine.STRIDE
            // Пайплайн принимает сэмпл всегда (коалесинг вместо отмены штриха).
            inputPipeline.push(
                phase,
                x.coerceIn(-1_000_000f, 1_000_000f),
                y.coerceIn(-1_000_000f, 1_000_000f),
                pressure,
                lastTiltX,
                lastTiltY,
                radius,
            )
            phase = PenPhase.MOVE
        }
        return true
    }

    internal fun cameraState(): CameraState =
        CameraState(cameraZoom, cameraPanX, cameraPanY, cameraRotationDeg, cameraFlipX, cameraFlipY)

    private fun publishCamera() {
        onCameraChanged?.invoke(cameraState())
    }

    private var cameraPublishNanos = 0L

    /**
     * Камера публикуется не чаще ~8 раз в секунду: подписчик — состояние Compose
     * (бейдж поворота в шапке), и запись на каждый тик вращения перекрашивала весь UI,
     * из-за чего вращение холста выглядело как «20 fps». Последнее значение досылается
     * отложенно, чтобы бейдж не застревал на промежуточном угле.
     */
    private val cameraPublishTimer = Timer(140) { if (!closed) publishCamera() }.apply { isRepeats = false }

    private fun publishCameraThrottled() {
        val now = System.nanoTime()
        cameraPublishTimer.stop()
        if (now - cameraPublishNanos < 120_000_000L) {
            cameraPublishTimer.restart()
            return
        }
        cameraPublishNanos = now
        publishCamera()
    }

    internal fun setCameraZoom(zoom: Float) {
        check(SwingUtilities.isEventDispatchThread())
        val previous = cameraZoom
        cameraZoom = clampZoom(zoom)
        cameraDirty = true
        publishCamera()
        // Размер курсора прицельных инструментов зависит от зума: обновляем только при
        // реальном изменении масштаба (сравнение в процентах, чтобы не дёргать toolkit зря).
        if ((previous * 100f).toInt() != (cameraZoom * 100f).toInt()) refreshCanvasCursor()
        if (!mouseDown) invalidateFrame()
    }

    internal fun zoomBy(factor: Float) {
        check(SwingUtilities.isEventDispatchThread())
        if (!factor.isFinite() || factor <= 0f) return
        setCameraZoom(cameraZoom * factor)
    }

    /**
     * Зум колесом с привязкой к курсору: точка холста под мышью остаётся на месте.
     *
     * Камера отображает точку кадра в экран как `экран = центр + zoom * смещение + pan`,
     * а pan хранится в пикселях кадра (как и в перетаскивании). Чтобы удержать точку под
     * курсором, pan пересчитывается как `p1 = p0 + (1 - f) * (s - центр - p0)`, где
     * `f = новыйZoom / старыйZoom`.
     */
    internal fun zoomAround(screenX: Int, screenY: Int, factor: Float) {
        check(SwingUtilities.isEventDispatchThread())
        if (!factor.isFinite() || factor <= 0f) return
        val image = frame ?: return
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        if (compW <= 0 || compH <= 0) return
        val oldZoom = cameraZoom
        val nextZoom = clampZoom(oldZoom * factor)
        // Курсор в пикселях кадра: именно в этих единицах живёт pan.
        val sx = screenX.toDouble() * image.width / compW
        val sy = screenY.toDouble() * image.height / compH
        val anchored = ZoomAnchor.panAfterZoom(cameraPanX, cameraPanY, oldZoom, nextZoom, sx, sy, image.width, image.height)
            ?: return
        cameraZoom = nextZoom
        cameraPanX = anchored.first.coerceIn(-1_000_000f, 1_000_000f)
        cameraPanY = anchored.second.coerceIn(-1_000_000f, 1_000_000f)
        cameraDirty = true
        publishCamera()
        invalidateFrame()
    }

    private fun setPan(panX: Float, panY: Float) {
        check(SwingUtilities.isEventDispatchThread())
        if (!panX.isFinite() || !panY.isFinite()) return
        cameraPanX = panX.coerceIn(-1_000_000f, 1_000_000f)
        cameraPanY = panY.coerceIn(-1_000_000f, 1_000_000f)
        cameraDirty = true
        publishCamera()
        invalidateFrame()
    }

    internal fun rotateCameraBy(deltaDegrees: Float) {
        check(SwingUtilities.isEventDispatchThread())
        if (!deltaDegrees.isFinite()) return
        cameraRotationDeg = ((cameraRotationDeg + deltaDegrees) % 360f + 360f) % 360f
        cameraDirty = true
        publishCameraThrottled()
        if (!mouseDown) invalidateFrame()
    }

    internal fun setCameraFlip(flipX: Boolean, flipY: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        cameraFlipX = flipX
        cameraFlipY = flipY
        cameraDirty = true
        publishCamera()
        if (!mouseDown) invalidateFrame()
    }

    internal fun resetCamera() {
        check(SwingUtilities.isEventDispatchThread())
        cameraZoom = 1f
        cameraPanX = 0f
        cameraPanY = 0f
        cameraRotationDeg = 0f
        cameraFlipX = false
        cameraFlipY = false
        cameraDirty = true
        publishCamera()
        if (!mouseDown) invalidateFrame()
    }

    /** Eyedropper: reads one rendered pixel and reports 0xAARRGGBB back on the EDT. */
    private fun pickColorAt(componentX: Int, componentY: Int) {
        val image = frame ?: return
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        if (compW <= 0 || compH <= 0) return
        // Кадр — это ровно то, что видит пользователь (с учётом камеры), поэтому пиксель
        // берётся по той же пропорции, что и компонент, без отдельной математики камеры.
        val px = (componentX.toLong() * image.width / compW).toInt().coerceIn(0, image.width - 1)
        val py = (componentY.toLong() * image.height / compH).toInt().coerceIn(0, image.height - 1)
        worker.execute {
            try {
                if (host == 0L) return@execute
                // sampleScreenPixel бросает, если кадр не прочитался: иначе кисть
                // молча становилась прозрачно-чёрной вместо цвета под курсором.
                val argb = NativeSmoke.sampleScreenPixel(host, px, py)
                if ((argb ushr 24) == 0) return@execute   // прозрачный пиксель — цвет не меняем
                SwingUtilities.invokeLater { if (!closed) onColorPicked?.invoke(argb) }
            } catch (_: Throwable) {
                // Picking is best-effort: a lost context is reported by the render loop.
            }
        }
    }

    private fun readPointFromNormalized(nx: Float, ny: Float, info: LayerInfo): Boolean {
        val geometry = canvasGeometry(info) ?: return false
        return readComponentPoint(nx * geometry.componentWidth, ny * geometry.componentHeight, info)
    }

    /** Пишет точку в [pendingPointX]/[pendingPointY]. false — точки нет (слой не готов). */
    private fun readPointForMouse(e: MouseEvent): Boolean {
        val info = inputPreviewLayer(latestLayerPanel) ?: return false
        return readComponentPoint(e.x.toFloat(), e.y.toFloat(), info)
    }

    private fun readComponentPoint(componentX: Float, componentY: Float, info: LayerInfo): Boolean {
        val geometry = canvasGeometry(info) ?: return false
        val result = previewCameraLayerPoint(
            componentX, componentY, geometry.componentWidth, geometry.componentHeight,
            geometry.imageWidth, geometry.imageHeight,
            geometry.canvasWidth, geometry.canvasHeight, geometry.layerOffsetX, geometry.layerOffsetY,
            cameraZoom, cameraPanX, cameraPanY, cameraRotationDeg, cameraFlipX, cameraFlipY,
        ) ?: return false
        pendingPointX = result.first
        pendingPointY = result.second
        return true
    }

    /** Метка последней записи о переполнении очереди ввода (не чаще раза в секунду). */
    private var lastOverflowLogNanos = 0L

    /**
     * Диагностика backpressure: переполнение больше не отменяет штрих, но должно быть видно.
     *
     * Раньше здесь штрих отменялся, и на холсте оставалась «линия из точечек». Теперь пайплайн
     * коалесирует промежуточные сэмплы; в лог уходит, сколько именно вытеснено за секунду.
     */
    private fun noteOverflowDiagnostics() {
        if (inputPipeline.overflowEvents == 0L) return
        val now = System.nanoTime()
        if (now - lastOverflowLogNanos <= 1_000_000_000L) return
        lastOverflowLogNanos = now
        VtLog.i("input", "очередь ввода: переполнений=${inputPipeline.overflowEvents} " +
            "коалесировано=${inputPipeline.coalesced} принудительно=${inputPipeline.forcedDrops} " +
            "в полёте=${inputPipeline.inFlightDrains} (штрих НЕ отменяется)")
    }

    private fun cancelMouseStroke() {
        if (!mouseDown || closed) return
        mouseDown = false; finishingStroke = true
        queueInput(PenPhase.CANCEL, lastPointX, lastPointY)
    }

    /**
     * Окно потеряло фокус при зажатом пере: завершаем штрих обычным UP.
     *
     * Паттерн Krita (`KisShortcutMatcher::lostFocusEvent` → `forceEndRunningShortcut`):
     * отпускание кнопки уже не придёт (фокус у другого окна), поэтому штрих нужно закрыть
     * самим — и закрыть как обычное завершение, чтобы нарисованное осталось в истории.
     *
     * @return true, если был активный штрих и он завершён.
     */
    internal fun finishActiveStrokeOnFocusLoss(): Boolean {
        check(SwingUtilities.isEventDispatchThread()) { "штрих завершается только на EDT" }
        if (closed) return false
        if (focusLossStrokeAction(mouseDown, finishingStroke) != FocusLossStrokeAction.FINISH) return false
        mouseDown = false
        finishingStroke = true
        queueInput(PenPhase.UP, lastPointX, lastPointY)
        VtLog.i("stroke", "окно потеряло фокус: штрих завершён как обычный UP (заливка/история сохранены)")
        return true
    }

    /**
     * EDT: сэмпл кладётся в кольцевую очередь, и только если дренаж ещё не запущен —
     * ставится одна задача воркера. Раньше на каждый сэмпл создавались задача, лямбда,
     * объект [PenEvent] и отдельный `invokeLater`; на 1000 Гц это была основная причина лага.
     */
    private fun queueInput(phase: PenPhase, rawX: Float, rawY: Float) {
        // Метка «перо живое»: по ней сторож ловит залипший штрих (потерянный WM_POINTERUP),
        // из-за которого каждая отмена отклонялась как «штрих не завершён».
        lastStrokeActivityNanos = System.nanoTime()
        strokeEngine.brushRadius = brushRadius
        when (phase) {
            PenPhase.DOWN -> {
                // Режим ввода, с которым начинается штрих: одна запись на штрих, не на сэмпл.
                flushStrokeInputPlanLog()
                // Касание проходит стабилизатор без фильтра: старт мазка ровно под пером.
                stabilizer.beginPoint(rawX, rawY)
                strokeEngine.begin(stabilizer.outX, stabilizer.outY, lastPressure)
                // Движок мог отбросить невалидную точку — тогда шлём касание как есть.
                if (strokeEngine.count == 0) {
                    inputPipeline.push(
                        PenPhase.DOWN,
                        rawX.coerceIn(-1_000_000f, 1_000_000f),
                        rawY.coerceIn(-1_000_000f, 1_000_000f),
                        lastPressure,
                        lastTiltX,
                        lastTiltY,
                        brushRadius,
                    )
                } else {
                    drainStrokeEngine(PenPhase.DOWN)
                }
            }
            PenPhase.MOVE -> {
                // Off — это действительно Off: в режиме без стабилизатора точка идёт в движок
                // как есть, ни EMA, ни разгона, ни промежуточного буфера.
                if (stabilizerActive()) {
                    stabilizer.filterPoint(rawX, rawY, true, stabilizerStrength)
                } else {
                    stabilizer.passthrough(rawX, rawY)
                }
                strokeEngine.move(stabilizer.outX, stabilizer.outY, lastPressure)
                drainStrokeEngine(PenPhase.MOVE)
            }
            PenPhase.UP -> {
                if (stabilizerActive()) {
                    stabilizer.finishPoint(rawX, rawY, true, stabilizerStrength)
                } else {
                    stabilizer.passthrough(rawX, rawY)
                }
                strokeEngine.end(stabilizer.outX, stabilizer.outY, lastPressure)
                drainStrokeEngine(PenPhase.MOVE)
                // UP терминален: пайплайн сохраняет его даже под переполнением, а отмена
                // штриха из-за очереди больше не практикуется вовсе.
                inputPipeline.push(
                    PenPhase.UP,
                    rawX.coerceIn(-1_000_000f, 1_000_000f),
                    rawY.coerceIn(-1_000_000f, 1_000_000f),
                    lastPressure,
                    lastTiltX,
                    lastTiltY,
                    brushRadius,
                )
            }
            PenPhase.CANCEL -> {
                strokeEngine.reset()
                stabilizer.reset()
                inputPipeline.push(
                    PenPhase.CANCEL,
                    rawX.coerceIn(-1_000_000f, 1_000_000f),
                    rawY.coerceIn(-1_000_000f, 1_000_000f),
                    lastPressure,
                    lastTiltX,
                    lastTiltY,
                    brushRadius,
                )
            }
        }
        noteOverflowDiagnostics()
        scheduleDrain()
    }

    private fun scheduleDrain() {
        // Один потребитель, независимо от частоты пера. Новая задача ставится в finally.
        if (!inputPipeline.tryAcquireDrain(limit = 1)) return
        worker.execute { drainInput() }
    }

    private fun penPhaseOf(wire: Int): PenPhase? = when (wire) {
        PenPhase.DOWN.wire -> PenPhase.DOWN
        PenPhase.MOVE.wire -> PenPhase.MOVE
        PenPhase.UP.wire -> PenPhase.UP
        PenPhase.CANCEL.wire -> PenPhase.CANCEL
        else -> null
    }

    /**
     * Воркер: разбирает ограниченную порцию очереди и
     * освобождает слот дренажа.
     *
     * Слот ровно один на задачу: раньше здесь на каждом витке занимался ещё один, и после
     * первого же штриха счётчик «в полёте» навсегда оставался положительным — новые
     * задачи дренажа переставали ставиться, а ввод молча копился в очереди.
     */
    private fun drainInput() {
        try {
            processInputSamples()
        } finally {
            inputPipeline.releaseDrain()
            // Пока слот был занят, EDT не мог поставить новую задачу: если сэмплы пришли
            // во время дренажа, ставим её сами — иначе они пролежали бы до следующего ввода.
            if (!inputQueue.isEmpty) scheduleDrain()
        }
    }

    /** Отправляет накопленную пачку MOVE-сэмплов одним нативным вызовом. */
    private fun flushMoveBatch(handle: Long) {
        if (moveBatch.isEmpty) return
        strokeBatchCount++
        if (handle != 0L) {
            moveFloats.clear()
            moveFloats.put(moveBatch.data, 0, moveBatch.count * StrokeBatchBuffer.STRIDE)
            val start = System.nanoTime()
            NativeSmoke.penMoveBatch(handle, moveBuffer, moveBatch.count)
            strokeRasterNanos += System.nanoTime() - start
        }
        moveBatch.reset()
    }

    private fun processInputSamples() {
        val handle = host
        if (handle == 0L) {
            // Хост исчез (потеря устройства, пересоздание, закрытие документа): событий
            // больше не будет. Раньше здесь просто очищалась очередь, а `finishingStroke`
            // оставался выставленным НАВСЕГДА — из-за этого `strokePending()` не давал
            // начать новый мазок, а отмена уходила в очередь, которую уже никто не
            // разбирал. В отчёте это выглядело как «Undo/Redo застряли».
            inputQueue.clear()
            moveBatch.reset()
            SwingUtilities.invokeLater {
                if (!closed) {
                    mouseDown = false
                    finishingStroke = false
                    pendingHistory.poll()?.let { undoSmart(it.redo) }
                }
            }
            return
        }
        val epoch = recoveryEpoch
        var failure: String? = null
        var ended = false
        try {
            // Не удерживаем render worker бесконечно, если перо пишет быстрее дренажа.
            var remaining = 256
            while (remaining-- > 0) {
                val wire = inputQueue.poll(inputSample)
                if (wire < 0) break
                val phase = penPhaseOf(wire) ?: continue
                if (workerTerminalFailure || epoch != recoveryEpoch) continue
                val x = inputSample[0]
                val y = inputSample[1]
                val pressure = inputSample[2]
                val tiltX = inputSample[3]
                val tiltY = inputSample[4]
                val rawRadius = inputSample[5]
                // takeIf вернул бы Float? с упаковкой на каждый сэмпл — здесь просто сравнение.
                val sampleRadius = if (rawRadius > 0f) rawRadius else brushRadius
                if (workerStrokeFailed) {
                    if (phase == PenPhase.UP || phase == PenPhase.CANCEL) ended = true
                    continue
                }
                val queued = (System.nanoTime() - inputQueue.lastPolledAtNanos).coerceAtLeast(0L)
                if (phase == PenPhase.DOWN) {
                    strokeQueueNanos = 0L
                    strokeQueueMaxNanos = 0L
                    strokeRasterNanos = 0L
                }
                strokeQueueNanos += queued
                strokeQueueMaxNanos = maxOf(strokeQueueMaxNanos, queued)
                strokeSampleCount++
                if (phase == PenPhase.MOVE) {
                    // Все MOVE подряд уходят одной пачкой: JNI-переход не на каждый сэмпл.
                    moveBatch.add(x, y, pressure, sampleRadius)
                    if (moveBatch.isFull) flushMoveBatch(handle)
                    continue
                }
                flushMoveBatch(handle)
                when (phase) {
                    PenPhase.DOWN -> {
                        strokeStartNanos = System.nanoTime()
                        strokeSampleCount = 1
                        strokeBatchCount = 0
                        workerStrokeFailed = !activeLayerIsVisible || timelinePlaybackActive
                        if (!workerStrokeFailed) {
                            val style = paintStyle
                            NativeSmoke.setPaintStyle(handle, style.r, style.g, style.b, style.opacity, style.alphaLock)
                            NativeSmoke.setBrushHardness(handle, brushHardness)
                            // Смоук: сила, длина переноса, spacing и влияние давления.
                            if (strokeTool == StrokeTool.SMUDGE) {
                                val smudge = smudgeSettings
                                NativeSmoke.setSmudgeParams(
                                    handle, smudge.strength, smudge.lengthPx, smudge.spacingPx,
                                    smudge.pressureInfluence,
                                )
                            }
                            val start = System.nanoTime()
                            NativeSmoke.penEvent(
                                handle, PenPhase.DOWN.wire, activeId, activeKind.wire, strokeTool.wire,
                                x, y, pressure, tiltX, tiltY, sampleRadius,
                            )
                            strokeRasterNanos += System.nanoTime() - start
                        }
                    }
                    PenPhase.MOVE -> NativeSmoke.penEvent(
                        handle, PenPhase.MOVE.wire, activeId, activeKind.wire, strokeTool.wire,
                        x, y, pressure, tiltX, tiltY, sampleRadius,
                    )
                    PenPhase.UP -> {
                        val start = System.nanoTime()
                        NativeSmoke.penEvent(
                            handle, PenPhase.UP.wire, activeId, activeKind.wire, strokeTool.wire,
                            x, y, pressure, tiltX, tiltY, brushRadius,
                        )
                        // Патч Undo: если снимок прямоугольника ещё едет с GPU, штрих
                        // остаётся «незавершённым» до следующего кадра — Undo не теряется.
                        val patchStart = System.nanoTime()
                        strokeRasterNanos += patchStart - start
                        pendingPatchStartedNanos = patchStart
                        pendingPatchWaiting = !recordStrokePatch()
                        publishStrokeAvailability()
                        // Диагностика лага: длительность штриха и стоимость завершения. Именно
                        // эта строка отличает «тормозит GPU» от «тормозит очередь сэмплов».
                        val patchMs = (System.nanoTime() - patchStart) / 1_000_000L
                        val strokeMs = if (strokeStartNanos != 0L)
                            (patchStart - strokeStartNanos) / 1_000_000L else 0L
                        lastStrokeMillis = strokeMs
                        lastStrokePatchMillis = patchMs
                        VtLog.i("stroke", "штрих: сэмплов=$strokeSampleCount пачек=$strokeBatchCount " +
                            "длительность=$strokeMs мс завершение=$patchMs мс отложенный патч=$pendingPatchWaiting " +
                            "очередь avg/max=%.2f/%.2f мс, растеризация JNI=%.2f мс".format(
                                strokeQueueNanos / 1e6 / strokeSampleCount.coerceAtLeast(1),
                                strokeQueueMaxNanos / 1e6, strokeRasterNanos / 1e6,
                            ))
                        if (pendingPatchWaiting) {
                            // Кадр может больше не заказываться (сцена не менялась) — опрос
                            // ведёт таймер, иначе штрих остался бы «в полёте» навсегда.
                            SwingUtilities.invokeLater { startPatchPollTimer() }
                        }
                        ended = !pendingPatchWaiting
                    }
                    PenPhase.CANCEL -> {
                        NativeSmoke.penEvent(
                            handle, PenPhase.CANCEL.wire, activeId, activeKind.wire, strokeTool.wire,
                            x, y, pressure, tiltX, tiltY, brushRadius,
                        )
                        ended = true
                    }
                }
            }
            flushMoveBatch(handle)
        } catch (e: Throwable) {
            moveBatch.reset()
            clearSessionHistoryOnWorker()
            val recovered = recoverAfterLoss(e)
            failure = if (recovered) null else "Stroke failed: ${diagnosticText(e.message)}"
            if (!recovered && !isPreviewContextLoss(e) && !workerStrokeFailed) {
                runCatching {
                    NativeSmoke.penEvent(
                        handle, PenPhase.CANCEL.wire, activeId, activeKind.wire, strokeTool.wire,
                        lastPointX, lastPointY, lastPressure, lastTiltX, lastTiltY, brushRadius,
                    )
                }
            }
            workerStrokeFailed = true
            ended = true
            if (!recovered && !isPreviewContextLoss(e)) publishRendererFailure(checkNotNull(failure))
        }
        val failedNow = failure
        // Один переход на EDT на всю пачку вместо одного на сэмпл.
        SwingUtilities.invokeLater {
            if (!closed) {
                if (failedNow != null) {
                    mouseDown = false
                    if (!failed) {
                        latestLayerPanel = latestLayerPanel.copy(error = failedNow)
                        onLayersChanged?.invoke(latestLayerPanel)
                    }
                }
                if (ended || failedNow != null) finishingStroke = false
                if (!failed) invalidateFrame()
                // Штрих завершился — самое время применить отложенные нажатия отмены:
                // раньше они отбрасывались именно в это окно (штрих ещё «в полёте»).
                if (ended) pendingHistory.poll()?.let { undoSmart(it.redo) }
            }
        }
    }

    private var workerTimelineSnapshot: EditableSessionModel.TimelineSnapshot? = null

    /** Worker snapshots are sent to the EDT in worker order. */
    private fun publishStrokeAvailability(navigation: Boolean = false) {
        val s = session
        val undo = s?.nextUndoTarget() != null
        val redo = s?.nextRedoTarget() != null
        val tlSnap = s?.let { model ->
            if (navigation) {
                workerTimelineSnapshot?.copy(activeIndex = model.activeFramePosition) ?: model.timelineSnapshot()
            } else model.timelineSnapshot()
        }
        workerTimelineSnapshot = tlSnap
        SwingUtilities.invokeLater {
            if (!closed) {
                latestTimelineSnapshot = tlSnap
                onStrokeHistoryChanged?.invoke(undo, redo)
                onTimelineChanged?.invoke(tlSnap)
            }
        }
    }

    private fun clearSessionHistoryOnWorker() {
        uploadedLayerGenerations.clear()
        uploadedCelBuffers.clear()
        layerUploadBuffer = null
        publishStrokeAvailability()
    }

    /** Worker only. Pure navigation keeps textures for cels shared by the old and new frames. */
    private fun syncSessionToHost(model: EditableSessionModel, reloadAllTextures: Boolean, navigation: Boolean = false) {
        // OpenToonz-правило: загрузка текстур/миниатюр — только рабочий поток. На EDT остаётся
        // постановка флагов и `invalidateFrame`. Проверка ловит регрессию сразу, а не «лагами окна».
        check(!SwingUtilities.isEventDispatchThread()) {
            "syncSessionToHost: текстуры и миниатюры грузятся только на рабочем потоке"
        }
        if (reloadAllTextures) {
            onionRevision.incrementAndGet()
            NativeSmoke.clearLayers(host)
            uploadedLayerGenerations.clear()
            uploadedCelBuffers.clear()
        }
        val candidates = if (model.compositeCanvas) model.layers else listOfNotNull(model.selectedEntry)
        val wanted = candidates.mapNotNull { entry ->
            if (entry.previewable) model.layerPixelsForFrame(entry.info.id)?.let { entry.info to it } else null
        }
        if (!reloadAllTextures && (navigation || !model.compositeCanvas)) {
            val keepIds = wanted.mapTo(HashSet(wanted.size)) { it.first.id }
            val stale = uploadedLayerGenerations.keys.filterNot(keepIds::contains)
            if (stale.isNotEmpty()) {
                NativeSmoke.dropLayers(host, stale.toIntArray())
                stale.forEach { uploadedLayerGenerations.remove(it); uploadedCelBuffers.remove(it) }
            }
        }
        var skipped = 0
        for ((info, bytes) in wanted) {
            if (uploadedCelBuffers[info.id] === bytes && uploadedLayerGenerations.containsKey(info.id)) continue
            // Отказ загрузки одного слоя не должен ронять весь документ: раньше PSD с одним
            // слоем больше лимита текстуры не открывался целиком («Host layer upload failed»).
            val uploaded = runCatching {
                val stride = Math.multiplyExact(info.width, 4)
                val direct = layerUploadBuffer?.takeIf { it.capacity() >= bytes.size }
                    ?: ByteBuffer.allocateDirect(bytes.size).also { layerUploadBuffer = it }
                direct.clear()
                direct.put(bytes)
                direct.flip()
                NativeSmoke.uploadLayer(host, info.id, info.width, info.height, direct, stride)
                val gen = NativeSmoke.layerGeneration(host, info.id)
                check(gen > 0) { "Missing native generation after layer upload" }
                uploadedLayerGenerations[info.id] = gen
                uploadedCelBuffers[info.id] = bytes
            }
            if (uploaded.isFailure) {
                skipped++
                VtLog.w("render", "слой ${info.id} «${info.name}» ${info.width}x${info.height} не загрузился: " +
                    "${uploaded.exceptionOrNull()?.message}")
            }
        }
        if (skipped > 0) {
            VtLog.w("render", "не загружено слоёв: $skipped из ${wanted.size} (лимиты текстур/памяти)")
        }
        applySceneConfiguration(model)
    }

    private fun applySceneConfiguration(model: EditableSessionModel) {
        // После первого изменения слой выводится в отдельном оверлее
        // (иначе под превью остаётся старая копия и слой выглядит «раздвоенным»).
        // Слой убирается из композита только когда оверлею есть что рисовать вместо него:
        // без снятого источника (readback не удался) слой остаётся в кадре, а не исчезает.
        val excluded = if (editTool != null && deformSource != null) deformHiddenLayerId else -1
        val spec = model.buildSceneSpec(uploadedLayerGenerations.keys, isolateSelectedLayer, excluded)
        NativeSmoke.configureScene(
            host,
            spec.canvasWidth, spec.canvasHeight,
            spec.ops, spec.params, spec.itemCount,
            spec.activeLayerId, spec.activeWidth, spec.activeHeight,
        )
        compositeSession = model.compositeCanvas
        passThroughIds = model.passThroughLayers()
        activeCanvasWidth = spec.canvasWidth
        activeCanvasHeight = spec.canvasHeight
        activeLayerOffsetX = spec.activeOffsetX
        activeLayerOffsetY = spec.activeOffsetY
        activeLayerIsVisible = spec.activeLayerId >= 0 &&
            (isolateSelectedLayer || model.isEffectivelyVisible(spec.activeLayerId)) &&
            !model.isLayerLockedEffective(spec.activeLayerId)
        check(layerState.open(model.documentId, model.currentLayerInfos)) { "Layer state sync failed: ${layerState.error}" }
        check(layerState.selectPhysicalIndex(model.selectedIndex)) { "Layer selection sync failed" }
        // Активный слой только что выбран: снимаем его CPU-копию здесь, в спокойный момент,
        // а не на первом нажатии пера (иначе чтение слоя попадает в strokeDown).
        prefetchActiveStrokeMirror(spec.activeLayerId)
    }

    /**
     * Пересобрать сцену под текущее состояние правки (рабочий поток).
     *
     * Нужна в трёх переходах: вход в инструмент, смена правимого слоя и выход из инструмента.
     * Раньше исключение слоя из композита не применялось вообще — превью рисовалось поверх
     * старой копии слоя, и «перемещённый» слой выглядел как два слоя.
     */
    private fun reapplySceneForDeform(reason: String) {
        val epoch = overlayEpoch
        val hiding = deformHiddenLayerId >= 0
        worker.execute {
            if (hiding && epoch != overlayEpoch) return@execute
            if (closed || failed || host == 0L) return@execute
            val model = session ?: return@execute
            runCatching { applySceneConfiguration(model) }
                .onFailure { VtLog.w("deform", "сцена правки не пересобрана: ${it.message}") }
            VtLog.i(
                "deform",
                "сцена правки: $reason (скрыт из композита=${deformHiddenLayerId}, " +
                    "правка=${editTool?.name ?: "нет"})",
            )
            if (hiding) SwingUtilities.invokeLater {
                if (!closed && !failed && epoch == overlayEpoch && editTool != null) requestEditCompose()
            }
        }
    }

    /** Слой, чью CPU-копию нужно снять заранее (просьба с EDT, исполнение — на рендер-потоке). */
    private val pendingMirrorPrefetchLayer = java.util.concurrent.atomic.AtomicInteger(-1)
    private val mirrorPrefetchQueued = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Заранее готовит CPU-копию активного слоя для следующего штриха.
     *
     * Чтение слоя с GPU разрешено только на рендер-потоке, поэтому с EDT (смена слоя,
     * открытие документа) просьба ставится в очередь рабочего потока. Ошибка не критична —
     * тогда копию снимет сам штрих, как раньше.
     */
    private fun prefetchActiveStrokeMirror(layerId: Int) {
        if (host == 0L || layerId < 0 || strokeActiveForPrefetch()) return
        pendingMirrorPrefetchLayer.set(layerId)
        if (!mirrorPrefetchQueued.compareAndSet(false, true)) return
        worker.execute {
            mirrorPrefetchQueued.set(false)
            val target = pendingMirrorPrefetchLayer.getAndSet(-1)
            if (target < 0 || closed || failed || host == 0L) return@execute
            noteD3DAccess("prefetch-mirror")
            runCatching { NativeSmoke.prefetchStrokeMirror(host, target) }
        }
    }

    /** Штрих в полёте: снимать копию слоя нельзя, её обновляет сам штрих. */
    private fun strokeActiveForPrefetch(): Boolean =
        mouseDown || finishingStroke || pendingPatchWaiting ||
            runCatching { NativeSmoke.strokePatchPending(host) }.getOrDefault(false)

    /**
     * Фиксирует Undo-патч завершённого штриха.
     *
     * Патч готовится нативным хостом **по грязному прямоугольнику** и без блокирующего
     * `Map`: пока GPU копирует область, штрих считается незавершённым (`finishingStroke`),
     * а Undo откладывается очередью, а не теряется. Раньше здесь на каждом касании пера
     * читался весь слой (staging 134 МБ), и FPS падал со 166 до 0.2.
     *
     * @return true — патч учтён (или его не требовалось); false — снимок ещё едет с GPU.
     */
    private fun recordStrokePatch(): Boolean {
        val model = checkNotNull(session) { "No active editable session" }
        val selected = checkNotNull(model.selectedEntry) { "No selected layer for committed stroke" }
        val expectedGen = checkNotNull(uploadedLayerGenerations[selected.info.id]) {
            "Selected layer has no uploaded generation"
        }
        if (NativeSmoke.strokePatchPending(host)) {
            pendingPatchLayerId = selected.info.id
            pendingPatchGeneration = expectedGen
            pendingPatchWidth = selected.info.width
            pendingPatchHeight = selected.info.height
            return false
        }
        applyStrokePatch(model, selected.info.id, expectedGen, selected.info.width, selected.info.height)
        return true
    }

    /**
     * Воркер: один такт опроса отложенного снимка.
     *
     * Возвращает управление сразу, если снимок ещё едет: GPU не ждём ни на EDT, ни на кадре.
     * По готовности (или по истечении 2 c) «штрих в полёте» снимается на EDT, и
     * отложенный Undo/Redo доигрывается — именно поэтому штрих не теряет шаг истории.
     */
    private fun pollPatchOnce() {
        if (!pendingPatchWaiting || workerTerminalFailure) return
        val ready = runCatching { completePendingStrokePatch() }.getOrDefault(true)
        if (ready) {
            val elapsed = System.nanoTime() - pendingPatchStartedNanos
            VtLog.i("stroke", "отложенный патч до готовности=%.2f мс".format(elapsed / 1e6))
            pendingPatchWaiting = false
            SwingUtilities.invokeLater {
                patchPollTimer?.stop()
                if (!closed) {
                    finishingStroke = false
                    pendingHistory.poll()?.let { undoSmart(it.redo) }
                    invalidateFrame()
                }
            }
            return
        }
        if (System.nanoTime() - pendingPatchStartedNanos <= 2_000_000_000L) return
        pendingPatchWaiting = false
        SwingUtilities.invokeLater {
            patchPollTimer?.stop()
            VtLog.w("history", "снимок области штриха не готов за 2 c — шаг Undo пропущен")
            if (!closed) {
                finishingStroke = false
                pendingHistory.poll()?.let { undoSmart(it.redo) }
            }
        }
    }

    /**
     * EDT: запускает опрос отложенного снимка.
     *
     * Раньше опрос жил только в голове кадра, поэтому «штрих в полёте» мог зависнуть
     * навсегда, если после UP кадр больше не заказывали (а сцена не менялась). Таймер
     * опрашивает воркер каждые [PATCH_POLL_MILLIS] мс, пока снимок не приедет или не
     * истекут 2 c; сам опрос D3D выполняется на рендер-потоке.
     */
    private fun startPatchPollTimer() {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed) return
        patchPollTimer?.stop()
        val timer = javax.swing.Timer(PATCH_POLL_MILLIS) { event ->
            if (closed || failed || !pendingPatchWaiting) {
                // Снимок доехал (или превью закрылось): опрос больше не нужен.
                (event.source as? javax.swing.Timer)?.stop()
                patchPollTimer = null
            } else if (patchPollQueued.compareAndSet(false, true)) {
                worker.execute {
                    try { pollPatchOnce() } finally { patchPollQueued.set(false) }
                }
            }
        }
        timer.isCoalesce = true
        timer.start()
        patchPollTimer = timer
    }

    /** Воркер: один такт ожидания отложенного снимка (без сна и без ожидания GPU в EDT). */
    private fun completePendingStrokePatch(): Boolean {
        val model = session ?: return true
        try {
            NativeSmoke.pollStrokePatch(host)
        } catch (e: Throwable) {
            VtLog.w("history", "снимок штриха: опрос не удался (${e.message}) — шаг Undo пропущен")
            return true
        }
        if (NativeSmoke.strokePatchPending(host)) return false
        applyStrokePatch(model, pendingPatchLayerId, pendingPatchGeneration, pendingPatchWidth,
            pendingPatchHeight)
        return true
    }

    /** Забирает готовый патч и пишет его в историю сессии. */
    private fun applyStrokePatch(
        model: EditableSessionModel,
        layerId: Int,
        expectedGen: Long,
        width: Int,
        height: Int,
    ) {
        // Заодно копим диагностику: сколько пикселей слоя читалось во время штриха.
        checkStrokeReadbacks(host)
        val blob = NativeSmoke.takeStrokePatch(host)
        // Нет патча — либо штрих ничего не изменил, либо патч больше бюджета истории.
        // Второй случай раньше означал «штрих откатан», то есть длинная линия исчезала
        // с холста. Теперь пиксели остаются, а шага Undo просто нет — сообщаем об этом
        // в журнал, чтобы «Ctrl+Z не отменил линию» не выглядел потерей истории.
        if (blob == null) {
            val skipped = runCatching { NativeSmoke.historySkipped(host) }.getOrDefault(0L)
            if (skipped != lastHistorySkipped) {
                lastHistorySkipped = skipped
                VtLog.w("history", "штрих оставлен без шага Undo: патч больше бюджета " +
                    "(всего таких штрихов=$skipped) — пиксели на холсте сохранены")
            }
            return
        }
        check(NativeSmoke.layerGeneration(host, layerId) == expectedGen) {
            "Stroke texture generation changed during commit"
        }
        val target = StrokePatchHistory.Target(model.documentId, layerId, expectedGen, width, height)
        val (before, after) = decodeNativeStrokePatch(blob, target)
        check(model.recordStroke(layerId, before, after)) { "Stroke patch rejected by working session budget" }
        uploadedCelBuffers.remove(layerId) // The patch changed this texture without a full upload.
        // Копия слоя обновлена патчем; если её не было (штрих ушёл без шага Undo) — снимаем
        // заранее, чтобы следующее нажатие пера не платило за чтение слоя.
        prefetchActiveStrokeMirror(layerId)
        if (model.activeCelIsSharedWithOnionNeighbor(
                layerId, onionSettings.before, onionSettings.after, onionSettings.keyframesOnly,
            )) onionRevision.incrementAndGet()
    }

    /**
     * Единый `Ctrl+Z` / `Ctrl+Shift+Z`: отменяет самую свежую запись — штрих или изменение
     * кадров (длительность cel'а, добавление кадра, перенос группы). Раньше здесь был только
     * штриховой стек, поэтому правки таймлайна «не отменялись вовсе».
     */
    internal fun undoSmart(redo: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        // Откладываем, а не отбрасываем: на большом холсте применение отмены и завершение
        // штриха идут секундами, и серия Ctrl+Z раньше просто терялась («undo не работает»).
        if ((historyBusy || finishingStroke) && !closed && !failed && !recovering && !mouseDown) {
            val queued = pendingHistory.push(redo)
            VtLog.i("history", "${if (redo) "redo" else "undo"}: отложен " +
                "(занята история=${historyBusy}, штрих завершается=$finishingStroke, " +
                if (queued) "в очереди ${pendingHistory.size}" else "очередь переполнена")
            return
        }
        if (closed || failed || recovering || historyBusy || mouseDown || finishingStroke) {
            // Причины те же, что у штриховой истории: сообщаем их в лог, а не молчим.
            VtLog.w("history", "undo/redo отклонён (redo=$redo): closed=$closed failed=$failed " +
                "recovering=$recovering busy=$historyBusy mouseDown=$mouseDown штрих=$finishingStroke")
            return
        }
        val model = session
        val target = model?.let {
            runCatching { if (redo) it.nextRedoTarget() else it.nextUndoTarget() }.getOrNull()
        }
        // Диагностика: без этой строки «Ctrl+Z нажимается, но ничего не делает» неотличим
        // от «история пуста» и от «ход ушёл в таймлайн».
        VtLog.i("history", "undo(redo=$redo): сессия=${model != null} " +
            "штрихи=${model?.strokeUndoDepth}/${model?.strokeRedoDepth} " +
            "таймлайн=${model?.timelineUndoDepth}/${model?.timelineRedoDepth} выбор=${target ?: "пусто"}")
        // Диагностика модели: метки выбора истории и память, которую держит только история.
        // По строке видно, почему ход ушёл не туда (штрихи/таймлайн) и не съела ли память отмену.
        if (target != null) VtLog.i("history", "модель: ${model?.undoDiagnostics()}")
        if (target == HistoryTarget.TIMELINE) {
            val action = if (redo) WorkingTimelineAction.REDO else WorkingTimelineAction.UNDO
            if (applyTimelineAction(action)) return
            // Таймлайн занят (идёт выбор слоя и т.п.) — пробуем штриховую историю.
        }
        moveStrokeHistory(redo)
    }

    internal fun moveStrokeHistory(redo: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        // Undo/redo больше не зависит от «замка операций» и busy панели слоёв: раньше
        // Ctrl+Z молча ничего не делал, если dialog забыл снять operationLocked или слой
        // остался в состоянии selecting. Остались только реальные причины отказа.
        if (closed || failed || recovering) {
            VtLog.w("history", "undo/redo отклонён (redo=$redo): closed=$closed failed=$failed recovering=$recovering")
            return
        }
        if (historyBusy) {
            VtLog.w("history", "undo/redo отклонён (redo=$redo): предыдущая операция истории ещё идёт")
            return
        }
        if (mouseDown || finishingStroke) {
            VtLog.w("history", "undo/redo отклонён (redo=$redo): штрих не завершён")
            return
        }
        historyBusy = true
        worker.execute {
            var failure: String? = null
            try {
                val model = session
                if (workerTerminalFailure || model == null) {
                    // Раньше этот путь молчал: «Ctrl+Z читается, но ничего не происходит».
                    VtLog.w("history", "undo/redo невозможен (redo=$redo): " +
                        "terminal=$workerTerminalFailure сессия=${model != null}")
                    SwingUtilities.invokeLater {
                        onActionRejected?.invoke("Undo: документ не готов")
                    }
                }
                if (!workerTerminalFailure && model != null) {
                    val applied = if (redo) model.redoEdit() else model.undoEdit()
                    if (applied == null) {
                        // Видимая обратная связь: иначе «Ctrl+Z не работает» невозможно отличить
                        // от «нечего отменять».
                        VtLog.i("history", "${if (redo) "redo" else "undo"}: история пуста")
                        SwingUtilities.invokeLater {
                            onActionRejected?.invoke(if (redo) "Redo: история пуста" else "Undo: история пуста")
                        }
                    }
                    if (applied != null) {
                        VtLog.i("history", "${if (redo) "redo" else "undo"}: применено (${applied.action::class.simpleName})")
                        invalidatePlaybackCache()
                        when (val act = applied.action) {
                            is EditableSessionModel.EditAction.Deformation ->
                                restoreDeformation(model, act, applied.redo, applied.switchedFrame)
                            is EditableSessionModel.EditAction.Stroke -> {
                                if (applied.switchedFrame || !uploadedLayerGenerations.containsKey(act.layerId)) {
                                    syncSessionToHost(model, reloadAllTextures = true)
                                } else {
                                    // Барьер: незакрытый штрих сначала фиксируется, иначе натив
                                    // отвечает «Stale texture generation or active stroke», и отмена
                                    // уходит в отказной путь вместо возврата пикселей.
                                    strokeBarrier("undo/redo слоя ${act.layerId}")
                                    val gen = uploadedLayerGenerations[act.layerId]
                                    val patch = if (applied.redo) act.after else act.before
                                    // Поколение текстуры могло смениться (деформация заменила слой
                                    // целиком). Раньше JNI-исключение уходило в общий catch и
                                    // убивало превью («Stroke history failed» → «Layer preview
                                    // unavailable»). Теперь это локальный отказ: штрихи слоя
                                    // сбрасываются, отмена идёт дальше по истории ключей.
                                    val restored = if (gen == null) {
                                        Result.failure(IllegalStateException("слой ${act.layerId} не загружен"))
                                    } else {
                                        runCatching {
                                            NativeSmoke.restoreLayerStrokePatch(
                                                host, act.layerId, gen, patch.x, patch.y, patch.width, patch.height, patch.rgba,
                                            )
                                        }
                                    }
                                    if (restored.isFailure) {
                                        VtLog.w("history", "штрих не восстановлен (${restored.exceptionOrNull()?.message}), перезагрузка из модели")
                                        syncSessionToHost(model, reloadAllTextures = true)
                                    } else {
                                        uploadedCelBuffers.remove(act.layerId)
                                        applySceneConfiguration(model)
                                    }
                                }
                            }
                            is EditableSessionModel.EditAction.ToggleVisibility,
                            is EditableSessionModel.EditAction.ReorderLayers,
                            is EditableSessionModel.EditAction.LayerOpacity -> {
                                applySceneConfiguration(model)
                            }
                            is EditableSessionModel.EditAction.LayerCurve -> {
                                // Кривая меняет только непрозрачность слоя: сцену пересобираем без текстур.
                                applySceneConfiguration(model)
                            }
                            is EditableSessionModel.EditAction.LayerStructure -> {
                                // Layers (and their textures) appear or disappear: rebuild the whole scene.
                                syncSessionToHost(model, reloadAllTextures = true)
                            }
                        }
                        if (applied.action is EditableSessionModel.EditAction.Stroke) SwingUtilities.invokeLater {
                            if (!closed && session === model && editTool != null) resetEditSourceAfterHistory()
                        }
                        val onionChanged = when (val action = applied.action) {
                            is EditableSessionModel.EditAction.Stroke ->
                                applied.switchedFrame || model.activeCelIsSharedWithOnionNeighbor(action.layerId)
                            else -> true
                        }
                        if (onionChanged) onionRevision.incrementAndGet()
                        publishLayers(LayerPanelState.from(layerState))
                        publishStrokeAvailability()
                    }
                }
            } catch (e: Throwable) {
                clearSessionHistoryOnWorker()
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) {
                    failure = "Stroke history failed: ${diagnosticDetail(e)}"
                    publishRendererFailure(checkNotNull(failure))
                }
            }
            SwingUtilities.invokeLater {
                historyBusy = false
                if (!closed && !failed) {
                    if (failure != null) { latestLayerPanel = latestLayerPanel.copy(error = failure); onLayersChanged?.invoke(latestLayerPanel) }
                    invalidateFrame()
                    // Отложенные нажатия Ctrl+Z/Y: применяем по одному, пока очередь не опустеет.
                    pendingHistory.poll()?.let { undoSmart(it.redo) }
                } else {
                    pendingHistory.clear()
                }
            }
        }
    }

    private fun publishLayers(snapshot: LayerPanelState) {
        val model = session
        val missingVisiblePsdPixels = if (model != null && activePsdPath != null && snapshot.error == null) {
            model.layers.count { entry ->
                val info = entry.info
                info.kindCode == 0 && info.width > 0 && info.height > 0 &&
                    model.isEffectivelyVisible(info.id) && !model.hasLayerPixelsAnywhere(info.id)
            }
        } else 0
        val merged = snapshot.copy(
            passThrough = passThroughIds,
            locked = model?.lockedLayers().orEmpty(),
            error = snapshot.error ?: if (missingVisiblePsdPixels > 0) {
                "PSD preview incomplete: $missingVisiblePsdPixels visible pixel layer(s) are not loaded."
            } else null,
        )
        SwingUtilities.invokeLater {
            if (!closed && !failed) {
                // Ничего не поменялось — не дёргаем Compose: на PSD с тысячами слоёв
                // каждая публикация перестраивала всю панель слоёв.
                if (merged == latestLayerPanel) return@invokeLater
                val selectionFinished = latestLayerPanel.selecting && !merged.selecting
                if (selectionFinished) operationEpoch++
                latestLayerPanel = merged; onLayersChanged?.invoke(merged)
                if (selectionFinished) pendingScrubIndex?.let { index ->
                    pendingScrubIndex = null
                    SwingUtilities.invokeLater { if (!closed) runTimelineAction(WorkingTimelineAction.SEEK, index, playback = false) }
                }
            }
        }
    }

    /**
     * Ручной перезапуск превью после фатального сбоя кадра.
     *
     * Снимает признак [failed], пересоздаёт нативный хост и заново загружает текстуры из
     * модели, поэтому открытый документ остаётся на месте. Раньше единственным выходом из
     * «холст замер, управление пропало» было создание нового проекта или перезапуск.
     */
    internal fun retryAfterFailure(): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed) return false
        if (!failed && !latestLayerPanel.unavailable) {
            // Превью работает: перезапуск не нужен (кнопка может быть видна из-за
            // некритичной ошибки панели слоёв).
            VtLog.i("render", "перезапуск превью не требуется: кадры идут нормально")
            return false
        }
        VtLog.w("render", "перезапуск превью после сбоя: ${lastError ?: "без текста"}")
        failed = false
        workerTerminalFailure = false
        lastError = null
        message = ""
        busy = false
        dirty = true
        frame = null
        presentMode = false
        presentSwapsEnabled = presentAllowed
        presentRetryDelayMs = 2_000L
        frameFailures = 0
        frameSafeModeTried = false
        forceHostRecreate = true
        timer.stop()
        // Панель перестаёт быть «недоступной»: интерфейс снова можно использовать.
        latestLayerPanel = latestLayerPanel.copy(unavailable = false, selecting = false, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        requestFrame()
        return true
    }

    /** Worker creates the snapshot; all renderer/UI state changes happen together on the EDT. */
    private fun publishRendererFailure(detail: String) {
        workerTerminalFailure = true
        val snapshot = if (isInteractiveSession) failedLayerPanel(layerState, detail) else null
        SwingUtilities.invokeLater {
            if (!closed) {
                busy = false; recovering = false; failed = true; timer.stop()
                mouseDown = false; finishingStroke = false; frame = null
                lastError = detail; message = "Renderer error: $detail"; canvas.repaint()
                val panel = (snapshot ?: latestLayerPanel).copy(selecting = false)
                latestLayerPanel = panel
                onLayersChanged?.invoke(panel)
            }
        }
    }

    private fun logPreviewRelatedFailures(error: Throwable) {
        relatedErrorLines(error, "Preview operation accompanying error").forEach(System.err::println)
    }

    /**
     * Open a PSD document on the live render worker. Возвращает false с причиной через
     * [openDocumentRejection], чтобы UI не молчал: раньше любой занятый флаг (например
     * «идёт выбор слоя») навсегда блокировал загрузку PSD.
     */
    internal fun openPsdDocument(path: String): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        VtLog.i("psd", "запрос открытия: $path (host=${host != 0L}, hostReady=$hostReady, busy=$busy, " +
            "selecting=${latestLayerPanel.selecting}, stroke=${strokePending()})")
        if (closed) { openDocumentRejection = "окно уже закрыто"; VtLog.w("psd", "отказ: окно закрыто"); return false }
        if (failed) { openDocumentRejection = "рендерер в состоянии ошибки"; VtLog.w("psd", "отказ: рендерер в ошибке"); return false }
        if (recovering) { openDocumentRejection = "идёт восстановление устройства"; VtLog.w("psd", "отказ: восстановление"); return false }
        if (operationLocked) { openDocumentRejection = "идёт другая операция"; VtLog.w("psd", "отказ: операция заблокирована"); return false }
        if (triangle) { openDocumentRejection = "диагностический режим"; return false }
        if (strokePending()) { openDocumentRejection = "не завершён штрих"; VtLog.w("psd", "отказ: незавершённый штрих"); return false }
        if (latestLayerPanel.selecting) {
            // Замок leftover от прерванной операции снимаем только если рабочий поток
            // простаивает: иначе это настоящая операция, и лезть в неё нельзя.
            if (busy) {
                openDocumentRejection = "идёт операция с документом"
                VtLog.w("psd", "отказ: рабочий поток занят (selecting leftover)")
                return false
            }
            VtLog.w("psd", "снят leftover-замок панели слоёв перед открытием")
            latestLayerPanel = latestLayerPanel.copy(selecting = false)
            onLayersChanged?.invoke(latestLayerPanel)
        }
        openDocumentRejection = null
        // Sprint 29-fix: чужой документ не наследует режим правки, кадр и размеры старого.
        resetForNewDocument(EditSessionResetPlan.forOpenedDocument())
        operationEpoch++
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) {
                // Раньше здесь терялся busy: холст оставался чёрным навсегда.
                SwingUtilities.invokeLater { busy = false }
                return@execute
            }
            val closeTracker = PsdCloseTracker()
            val startedAt = System.nanoTime()
            taskName = "openPsd"
            taskStartedAt = startedAt
            try {
                check(host != 0L) { "Preview is still starting" }
                VtLog.i("psd", "рабочий поток: начинаем разбор $path (host=$host)")
                val candidateState = DesktopLayerState()
                val loaded = loadPsdEditableSession(path, null, candidateState, closeTracker)
                val decoded = loaded.layers.count { loaded.hasLayerPixelsAnywhere(it.info.id) }
                val total = loaded.layers.size
                lastOpenSummary = if (decoded < total) {
                    "PSD: слоёв $total, декодировано $decoded — остальные раскодируются при выборе"
                } else {
                    "PSD: открыто, слоёв $total"
                }
                VtLog.i("psd", "разбор завершён за ${(System.nanoTime() - startedAt) / 1_000_000} ms: " +
                    "слоёв=$total, декодировано=$decoded, кадров=${loaded.frameCount}")
                activePsdPath = path
                originalPsdBaseline = candidateState.layers.toList()
                session = loaded
                isolateSelectedLayer = false
                syncSessionToHost(loaded, reloadAllTextures = true)
                publishLayers(LayerPanelState.from(layerState))
                publishStrokeAvailability()
                SwingUtilities.invokeLater {
                    if (!closed) {
                        ensurePointerAdapterInstalled()
                        invalidateFrame()
                    }
                }
            } catch (e: Throwable) {
                VtLog.e("psd", "открытие не удалось: $path — ${diagnosticDetail(e)}", e)
                logPreviewRelatedFailures(e)
                val closeFailure = psdCloseFailureDetail(closeTracker, e)
                if (closeFailure != null) {
                    VtLog.e("psd", "закрытие файла тоже упало: $closeFailure")
                    publishRendererFailure(closeFailure)
                    return@execute
                }
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) {
                    publishLayers(LayerPanelState.from(layerState, diagnosticDetail(e)))
                }
            } finally {
                taskStartedAt = 0L
                taskName = ""
                // Замок панели снимаем в любом случае: иначе следующая загрузка PSD
                // молча ничего не делает (это и выглядело как «PSD не грузятся»).
                SwingUtilities.invokeLater {
                    if (!closed && latestLayerPanel.selecting) {
                        latestLayerPanel = latestLayerPanel.copy(selecting = false)
                        onLayersChanged?.invoke(latestLayerPanel)
                    }
                }
            }
        }
        return true
    }

    /**
     * Открывает проект `.vtproj` (полный документ: холст, слои, кадры и рисунки) на рабочем
     * потоке. Отдельный путь от PSD: пиксели уже наши, декодировать нечего.
     */
    internal fun openProjectDocument(path: String): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        VtLog.i("project", "открытие проекта: $path (host=${host != 0L}, busy=$busy)")
        if (closed || failed || recovering || operationLocked || triangle || strokePending()) {
            openDocumentRejection = "рендерер занят"
            VtLog.w("project", "отказ: рендерер занят (closed=$closed failed=$failed recovering=$recovering locked=$operationLocked)")
            return false
        }
        if (latestLayerPanel.selecting && busy) {
            openDocumentRejection = "идёт операция с документом"
            return false
        }
        openDocumentRejection = null
        // Sprint 29-fix: чужой документ не наследует режим правки, кадр и размеры старого.
        resetForNewDocument(EditSessionResetPlan.forOpenedDocument())
        operationEpoch++
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) return@execute
            taskName = "openProject"
            taskStartedAt = System.nanoTime()
            val startedAt = System.nanoTime()
            try {
                check(host != 0L) { "Preview is still starting" }
                val loaded = EditableSessionModel.loadProject(Path.of(path))
                activePsdPath = null
                activeProjectPath = path
                originalPsdBaseline = emptyList()
                session = loaded
                isolateSelectedLayer = false
                syncSessionToHost(loaded, reloadAllTextures = true)
                publishLayers(LayerPanelState.from(layerState))
                publishStrokeAvailability()
                lastOpenSummary = "Проект: кадров ${loaded.frameCount}, слоёв ${loaded.layers.size}"
                VtLog.i("project", "проект открыт за ${(System.nanoTime() - startedAt) / 1_000_000} ms: " +
                    "кадров=${loaded.frameCount}, слоёв=${loaded.layers.size}")
                SwingUtilities.invokeLater {
                    if (!closed) {
                        ensurePointerAdapterInstalled()
                        invalidateFrame()
                    }
                }
            } catch (e: Throwable) {
                VtLog.e("project", "проект не открылся: $path", e)
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) {
                    publishRendererFailure(diagnosticDetail(e))
                }
            } finally {
                taskStartedAt = 0L
                taskName = ""
                SwingUtilities.invokeLater {
                    if (!closed && latestLayerPanel.selecting) {
                        latestLayerPanel = latestLayerPanel.copy(selecting = false)
                        onLayersChanged?.invoke(latestLayerPanel)
                    }
                }
            }
        }
        return true
    }

    /** Сохраняет текущий проект в [path] на рабочем потоке; результат — через [onDone]. */
    internal fun saveProject(path: String, onDone: (String?) -> Unit) {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || operationLocked) {
            onDone("рендерер занят")
            return
        }
        if (strokePending()) {
            onDone("не завершён штрих")
            return
        }
        operationLocked = true
        worker.execute {
            taskName = "saveProject"
            taskStartedAt = System.nanoTime()
            var failure: String? = null
            try {
                val model = session ?: error("нет открытого документа")
                model.saveProject(Path.of(path))
                activeProjectPath = path
                VtLog.i("project", "сохранено: $path")
            } catch (e: Throwable) {
                failure = diagnosticDetail(e)
                VtLog.e("project", "сохранение не удалось: $path", e)
            } finally {
                taskStartedAt = 0L
                taskName = ""
                SwingUtilities.invokeLater {
                    operationLocked = false
                    if (!closed) onDone(failure)
                }
            }
        }
    }

    /**
     * Эскиз текущего кадра для списка недавних проектов. Считается на рабочем потоке
     * по модели (без обращения к GPU) и отдаётся обратно на EDT.
     */
    internal fun captureThumbnail(onReady: (java.awt.image.BufferedImage?) -> Unit) {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed) {
            onReady(null)
            return
        }
        worker.execute {
            val image = runCatching {
                val model = session
                if (model == null) null else model.renderExportFrame(model.activeFramePosition)
            }.getOrNull()
            SwingUtilities.invokeLater { if (!closed) onReady(image) }
        }
    }

    internal fun newStarterDocument(
        width: Int = EditableSessionModel.STARTER_WIDTH,
        height: Int = EditableSessionModel.STARTER_HEIGHT,
    ): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        // Возвращаем false вместо тихого выхода: раньше «New Project» из открытого проекта
        // молча ничего не делал, и это выглядело как «нельзя создать проект».
        if (closed || failed || recovering || operationLocked || triangle || strokePending() ||
            latestLayerPanel.selecting
        ) {
            return false
        }
        // Sprint 29-fix: новый проект не наследует инструмент правки, кадр и размеры старого.
        resetForNewDocument(EditSessionResetPlan.FOR_NEW_DOCUMENT)
        operationEpoch++
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) return@execute
            try {
                check(host != 0L) { "Preview is still starting" }
                val fresh = EditableSessionModel.starter(width, height)
                activePsdPath = null
                originalPsdBaseline = emptyList()
                session = fresh
                isolateSelectedLayer = false
                syncSessionToHost(fresh, reloadAllTextures = true)
                publishLayers(LayerPanelState.from(layerState))
                publishStrokeAvailability()
                SwingUtilities.invokeLater {
                    if (!closed) {
                        ensurePointerAdapterInstalled()
                        invalidateFrame()
                    }
                }
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            }
        }
        return true
    }

    /** Switch active layer while retaining strokes drawn on all layers. */
    internal fun selectLayer(index: Int): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || timelinePlaybackActive || !isInteractiveSession || strokePending()) return false
        if (planSelectionRequest(latestLayerPanel, index) != SelectionRequest.START) return false
        operationEpoch++ // invalidate callbacks racing with the selection start
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) return@execute
            val closeTracker = PsdCloseTracker()
            try {
                check(host != 0L) { "Preview is still starting" }
                val model = checkNotNull(session) { "Session not initialized" }
                val targetEntry = model.layers.getOrNull(index)
                    ?: throw IllegalArgumentException("Invalid layer index: $index")
                require(targetEntry.previewable) {
                    "Selected PSD record is not a supported non-empty pixel layer within the $MAX_PREVIEW_BYTES_LABEL preview limit"
                }
                val psd = activePsdPath
                if (psd != null && !model.hasLayerPixels(targetEntry.info.id)) {
                    ensurePsdLayerDecodedInSession(psd, targetEntry.info.id, originalPsdBaseline, model, closeTracker)
                }
                check(model.selectLayerIndex(index)) { "Layer selection failed for index $index" }
                syncSessionToHost(model, reloadAllTextures = false)
                publishLayers(LayerPanelState.from(layerState))
                publishStrokeAvailability()
                SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
            } catch (e: Throwable) {
                logPreviewRelatedFailures(e)
                val closeFailure = psdCloseFailureDetail(closeTracker, e)
                if (closeFailure != null) { publishRendererFailure(closeFailure); return@execute }
                if (!recoverAfterLoss(e)) {
                    if (isPreviewContextLoss(e)) {
                    SwingUtilities.invokeLater { if (!closed) { busy = false; invalidateFrame() } }
                    return@execute
                }
                    val detail = diagnosticDetail(e)
                    if (selectionNeedsShutdown(e)) publishRendererFailure(detail)
                    else {
                        publishLayers(LayerPanelState.from(layerState, detail))
                        publishStrokeAvailability()
                    }
                }
            }
        }
        return true
    }

    internal fun toggleLayerVisibility(index: Int): Boolean =
        mutateSession(reloadTextures = false) { it.toggleVisibility(index) }

    internal fun reorderLayer(index: Int, delta: Int): Boolean =
        (delta == -1 || delta == 1) && mutateSession(reloadTextures = false) { it.moveLayer(index, delta) }

    /** Shared guard for the layer/cel/opacity mutations below. */
    private fun canEditSession(): Boolean =
        !closed && !failed && !recovering && !operationLocked && !timelinePlaybackActive && isInteractiveSession &&
            !strokePending() && !latestLayerPanel.selecting

    internal fun showSelectedLayerInIsolation(enabled: Boolean): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (!canEditSession()) return false
        historyBusy = true // keep input aligned with the framebuffer during the view switch
        operationEpoch++
        worker.execute {
            try {
                val model = session ?: return@execute
                isolateSelectedLayer = enabled
                applySceneConfiguration(model)
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            } finally {
                SwingUtilities.invokeLater {
                    historyBusy = false
                    if (!closed) invalidateFrame()
                }
            }
        }
        return true
    }

    /**
     * Runs a model mutation on the render worker, then refreshes textures/scene and republishes the panel.
     * [reloadTextures] rebuilds every layer texture (needed when layers or exposed cels change).
     */
    private fun mutateSession(reloadTextures: Boolean, mutation: (EditableSessionModel) -> Boolean): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (!canEditSession()) return false
        operationEpoch++
        worker.execute {
            if (workerTerminalFailure) return@execute
            try {
                val model = session ?: return@execute
                if (mutation(model)) {
                    if (reloadTextures) syncSessionToHost(model, reloadAllTextures = true)
                    else applySceneConfiguration(model)
                    invalidatePlaybackCache()
                    onionRevision.incrementAndGet()
                    publishLayers(LayerPanelState.from(layerState))
                    publishStrokeAvailability()
                    SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
                }
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            }
        }
        return true
    }

    /**
     * Меняет длительность группы рисунков с автоподтяжкой следующих кадров: одна запись истории,
     * поэтому `Ctrl+Z` возвращает и длину, и позиции сдвинутых кадров.
     */
    internal fun rippleDeleteFrames(indices: Set<Int>): Boolean =
        mutateSession(reloadTextures = true) { it.rippleDeleteFrames(indices) }

    internal fun resizeCelGroup(layerId: Int, frameIndex: Int, newLength: Int): Boolean =
        mutateSession(reloadTextures = false) { it.resizeCelGroup(layerId, frameIndex, newLength) }

    internal fun resizeCelGroupLeft(layerId: Int, frameIndex: Int, newStart: Int): Boolean =
        mutateSession(reloadTextures = false) { it.resizeCelGroupLeft(layerId, frameIndex, newStart) }

    /** Сдвиг всей дорожки группы (папки) по времени — одна запись истории. */
    internal fun shiftCelGroup(groupLayerId: Int, delta: Int): Boolean =
        mutateSession(reloadTextures = false) { it.shiftCelGroup(groupLayerId, delta) }

    /** Кнопки `+1`/`-1` у группы рисунков. */
    internal fun stepCelGroupLength(layerId: Int, frameIndex: Int, delta: Int): Boolean =
        mutateSession(reloadTextures = false) { it.stepCelGroupLength(layerId, frameIndex, delta) }

    /** Устанавливает кривую слоя (null снимает анимацию) одной записью Undo. */
    internal fun setLayerCurve(layerId: Int, curve: AnimationCurve?): Boolean =
        mutateSession(reloadTextures = false) { it.setLayerCurve(layerId, curve) }

    /** Текущая кривая слоя — для панели редактора кривых. */
    internal fun layerCurve(layerId: Int): AnimationCurve? = session?.layerCurve(layerId)

    /** Editable per-layer opacity (0..1); composed by the renderer and by every export path. */
    internal fun setLayerOpacity(index: Int, opacity: Float): Boolean =
        mutateSession(reloadTextures = false) { it.setLayerOpacity(index, opacity) }

    /** Add Layer: a new raster layer with an empty cel on the active frame. */
    internal fun addLayer(): Boolean = mutateSession(reloadTextures = true) { it.addLayer() }

    /** Add Group: an empty folder above the selection. */
    internal fun addGroup(): Boolean = mutateSession(reloadTextures = true) { it.addGroup() }

    /** Group the selected raster layer into a new folder that keeps it selected. */
    internal fun groupSelectedLayer(): Boolean = mutateSession(reloadTextures = false) { it.groupSelectedLayer() }

    internal fun groupLayers(layerIds: Set<Int>): Boolean = mutateSession(reloadTextures = false) { it.groupLayers(layerIds) }

    internal fun moveLayerByDrop(layerId: Int, target: LayerDropTarget): Boolean =
        mutateSession(reloadTextures = false) { it.applyLayerDrop(layerId, target) }

    internal fun moveLayerOutOfGroup(layerId: Int): Boolean =
        mutateSession(reloadTextures = false) { it.moveLayerOutOfGroup(layerId) }

    internal fun toggleLayerLock(layerId: Int): Boolean = mutateSession(reloadTextures = false) { it.toggleLayerLock(layerId) }

    /** Переименование слоя из панели слоёв (двойной клик по названию). */
    internal fun renameLayer(layerId: Int, name: String): Boolean =
        mutateSession(reloadTextures = false) { it.renameLayer(layerId, name) }

    /** Delete the selected layer (and its folder children); undo restores the pixels. */
    internal fun deleteSelectedLayer(): Boolean {
        val index = latestLayerPanel.selectedIndex ?: return false
        return deleteLayer(index)
    }

    internal fun deleteLayer(index: Int): Boolean {
        val id = latestLayerPanel.layers.getOrNull(index)?.id ?: return false
        return mutateSession(reloadTextures = true) { model ->
            val currentIndex = model.layers.indexOfFirst { it.info.id == id }
            currentIndex >= 0 && model.deleteLayer(currentIndex)
        }
    }

    /** Timeline: start an empty cel for the selected layer at the active frame. */
    internal fun addCelForSelectedLayer(): Boolean = mutateSession(reloadTextures = true) {
        it.selectedEntry?.let { entry -> it.addCel(entry.info.id) } ?: false
    }

    internal fun duplicateCelForSelectedLayer(): Boolean = mutateSession(reloadTextures = true) {
        it.selectedEntry?.let { entry -> it.duplicateCel(entry.info.id) } ?: false
    }

    internal fun extendCelForSelectedLayer(): Boolean = mutateSession(reloadTextures = true) {
        it.selectedEntry?.let { entry -> it.extendCel(entry.info.id) } ?: false
    }

    internal fun deleteCelForSelectedLayer(): Boolean = mutateSession(reloadTextures = true) {
        it.selectedEntry?.let { entry -> it.deleteCel(entry.info.id) } ?: false
    }

    /** Turns the onion-skin overlay on/off and refreshes the cached previous/next frame images. */
    internal fun setOnionSkin(enabled: Boolean) {
        setOnionSettings(onionSettings.copy(enabled = enabled))
    }

    /**
     * Расширенная калька: число кадров до/после, общая непрозрачность, затухание и тинты.
     * Настройки влияют только на превью: кадры, слои и экспорт не меняются.
     */
    internal fun setOnionSettings(settings: OnionSkinSettings) {
        check(SwingUtilities.isEventDispatchThread())
        val next = settings.clamped
        if (next == onionSettings) return
        val wasEnabled = onionSettings.enabled
        onionSettings = next
        onionRevision.incrementAndGet()
        if (!next.enabled) {
            paintedOnionImages = OnionImages()
            if (wasEnabled) {
                invalidateFrame()
                canvas.repaint()
            }
        } else {
            invalidateFrame()
        }
    }

    /** Play Resolution: Auto (100 %), 75 % или 50 % во время воспроизведения. */
    internal fun setPlayResolution(resolution: PlayResolution) {
        check(SwingUtilities.isEventDispatchThread())
        if (playResolution == resolution) return
        playResolution = resolution
        // Смена качества сбрасывает кэш: кадры другого размера в нём бесполезны.
        worker.execute { playFrameCache.invalidateAll() }
        if (timelinePlaybackActive) invalidateFrame()
    }

    enum class WorkingTimelineAction {
        PREVIOUS, NEXT, NEXT_WRAP, SEEK, ADD_BLANK, DUPLICATE, HOLD, DELETE, UNDO, REDO,

        /** Sprint 23: очистить рисунок активного слоя на текущем кадре (cel остаётся). */
        CLEAR_CEL,

        /** Sprint 23: переход к следующему/предыдущему ключевому кадру — навигация, не правка. */
        NEXT_KEY,
        PREV_KEY,
    }

    internal fun applyTimelineAction(action: WorkingTimelineAction, seekIndex: Int? = null): Boolean =
        runTimelineAction(action, seekIndex, playback = false)

    internal fun advancePlayback(loop: Boolean, inFrame: Int = 0, outFrame: Int = Int.MAX_VALUE): Boolean =
        runTimelineAction(WorkingTimelineAction.NEXT_WRAP, null, playback = true, range = inFrame to outFrame, wrapRange = loop)

    private fun runTimelineAction(
        action: WorkingTimelineAction, seekIndex: Int?, playback: Boolean,
        range: Pair<Int, Int>? = null, wrapRange: Boolean = false,
    ): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (action == WorkingTimelineAction.SEEK && latestLayerPanel.selecting && seekIndex != null && !closed && !failed) {
            pendingScrubIndex = seekIndex
            return true
        }
        if (closed || failed || recovering || operationLocked || !isInteractiveSession || strokePending() || latestLayerPanel.selecting) {
            // Раньше кнопки кадров просто «не срабатывали»: незавершённый штрих или выбор
            // слоя блокировали действие без единого слова. Теперь причина видна в статусе.
            val reason = when {
                closed || failed -> "рендерер остановлен"
                recovering || operationLocked -> "идёт операция с документом"
                !isInteractiveSession -> "нет открытого документа"
                strokePending() -> "не завершён штрих — отпустите перо и повторите"
                else -> "идёт выбор слоя"
            }
            VtLog.w("timeline", "действие $action отклонено: $reason")
            onActionRejected?.invoke("Кадр: $reason")
            return false
        }
        if (playbackTickPending || playback != timelinePlaybackActive) return false
        if (playback) playbackTickPending = true
        operationEpoch++
        worker.execute {
            try {
                if (workerTerminalFailure || (playback && !timelinePlaybackActive)) return@execute
                val model = session ?: return@execute
                val changed = when (action) {
                    WorkingTimelineAction.PREVIOUS -> model.stepFrame(-1, wrap = false)
                    WorkingTimelineAction.NEXT -> model.stepFrame(1, wrap = false)
                    WorkingTimelineAction.NEXT_WRAP -> if (range != null) model.stepFrameInRange(range.first, range.second, wrapRange)
                        else model.stepFrame(1, wrap = true)
                    WorkingTimelineAction.SEEK -> if (seekIndex != null) model.seekFrame(seekIndex) else false
                    WorkingTimelineAction.ADD_BLANK -> model.addBlankFrame()
                    WorkingTimelineAction.DUPLICATE -> model.duplicateActiveFrame()
                    WorkingTimelineAction.HOLD -> model.holdFrame()
                    WorkingTimelineAction.DELETE -> model.deleteActiveFrame()
                    WorkingTimelineAction.UNDO -> model.undoTimeline()
                    WorkingTimelineAction.REDO -> model.redoTimeline()
                    WorkingTimelineAction.CLEAR_CEL -> model.selectedEntry?.let { model.clearActiveCel(it.info.id) } ?: false
                    WorkingTimelineAction.NEXT_KEY -> model.stepKeyframe(1)
                    WorkingTimelineAction.PREV_KEY -> model.stepKeyframe(-1)
                }
                if (!changed && (action == WorkingTimelineAction.UNDO || action == WorkingTimelineAction.REDO)) {
                    // В таймлайне нечего отменять: отдаём нажатие штриховой истории,
                    // иначе Ctrl+Z «срабатывает» и ничего не делает.
                    val redo = action == WorkingTimelineAction.REDO
                    VtLog.i("history", "правок таймлайна нет — отдаю ${if (redo) "redo" else "undo"} штрихам")
                    SwingUtilities.invokeLater { if (!closed && !failed) moveStrokeHistory(redo) }
                }
                if (changed) {
                    val navigation = when (action) {
                        WorkingTimelineAction.PREVIOUS, WorkingTimelineAction.NEXT,
                        WorkingTimelineAction.NEXT_WRAP, WorkingTimelineAction.SEEK,
                        WorkingTimelineAction.NEXT_KEY, WorkingTimelineAction.PREV_KEY -> true
                        else -> false
                    }
                    onionRevision.incrementAndGet()
                    if (!navigation) invalidatePlaybackCache()
                    syncSessionToHost(model, reloadAllTextures = !navigation, navigation = navigation)
                    if (!navigation) publishLayers(LayerPanelState.from(layerState))
                    publishStrokeAvailability(navigation = navigation)
                    SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
                }
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            } finally {
                if (playback) SwingUtilities.invokeLater { playbackTickPending = false }
            }
        }
        return true
    }

    /** Renders working timeline frames (including all drawn layer strokes, visibility, and layer order) on the render worker
     * and encodes them to PNG/ZIP/GIF/MOV using FrameExporter's non-overwriting publication. */
    internal fun exportWorkingSession(
        format: ExportFormat,
        fps: Int,
        output: Path,
        range: com.vibetoon.desktop.export.ExportFrameRange? = null,
        onResult: (ExportResult) -> Unit,
    ): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (!lockOperations()) return false
        worker.execute {
            val result = try {
                val model = checkNotNull(session) { "No active session to export" }
                val psd = activePsdPath
                if (psd != null) {
                    require(Path.of(psd).toAbsolutePath().normalize() != output.toAbsolutePath().normalize()) {
                        "Output must differ from input"
                    }
                }
                // PNG — один кадр (активный), остальные форматы — ролик или выбранный диапазон.
                val frames = model.renderExportFrames(range, singleActiveOnly = format == ExportFormat.PNG)
                require(frames.isNotEmpty()) { "Export range is empty" }
                if (range != null) {
                    VtLog.i("export", "диапазон: ${range.summary(model.frameCount)}, кадров к записи ${frames.size}")
                }
                FrameExporter.export(frames, fps, format, output)
            } catch (e: Exception) {
                ExportResult.Failure(
                    "Export failed: ${diagnosticDetail(e)}",
                    relatedErrorLines(e, "Export accompanying error"),
                )
            }
            SwingUtilities.invokeLater {
                if (!closed) {
                    unlockOperations()
                    onResult(result)
                }
            }
        }
        return true
    }

    /** Worker only. Recovery reloads the original selected PSD layer or starter canvas, never pretends edits survived. */
    private fun recoverAfterLoss(e: Throwable): Boolean {
        if (!isPreviewContextLoss(e)) return false
        recovering = true
        VtLog.w("render", "восстановление D3D11: пересоздание устройства и ресурсов")
        clearSessionHistoryOnWorker()
        recoveryEpoch++ // reject input that was queued for the destroyed host
        workerStrokeFailed = true
        return try {
            val old = host; host = 0L
            if (old != 0L) NativeSmoke.closeHost(old)
            if (failRecoveryForSmoke) { failRecoveryForSmoke = false; error("Synthetic context recovery failure") }
            host = if (triangle) NativeSmoke.createTriangleHost(hostWidth, hostHeight) else NativeSmoke.createHost(hostWidth, hostHeight)
            applyPressureResponse(host)
            val psd = activePsdPath
            var editsSurvived = false
            if (psd != null) {
                val previousSelectedId = layerState.selectedLayer?.id
                val reloaded = loadPsdEditableSession(psd, layerIndex, layerState)
                originalPsdBaseline = layerState.layers.toList()
                if (previousSelectedId != null) {
                    val idx = reloaded.layers.indexOfFirst { it.info.id == previousSelectedId && it.previewable }
                    if (idx >= 0) {
                        ensurePsdLayerDecodedInSession(psd, previousSelectedId, originalPsdBaseline, reloaded)
                        reloaded.selectLayerIndex(idx)
                    }
                }
                session = reloaded
                syncSessionToHost(reloaded, reloadAllTextures = true)
            } else if (session != null && !triangle) {
                // Проект: пиксели живут в модели, поэтому потеря устройства не отнимает
                // работу — после пересоздания хоста текстуры просто загружаются заново.
                // Раньше здесь создавался пустой стартовый холст, то есть рисунок пропадал.
                val kept = checkNotNull(session)
                isolateSelectedLayer = false
                syncSessionToHost(kept, reloadAllTextures = true)
                editsSurvived = true
            } else if (enableStarterCanvas && !triangle) {
                val fresh = EditableSessionModel.starter()
                session = fresh
                isolateSelectedLayer = false
                syncSessionToHost(fresh, reloadAllTextures = true)
            }
            recoveryCount++
            VtLog.i("render", "восстановление D3D11 завершено (попытка ${recoveryCount}); ресурсы исходной модели загружены")
            if (isInteractiveSession) {
                // Сообщение об ошибке показываем только когда правки действительно потеряны.
                val note = if (editsSurvived) null else "Render device reset: unsaved preview edits were lost"
                publishLayers(LayerPanelState.from(layerState, note))
                publishStrokeAvailability()
            }
            SwingUtilities.invokeLater {
                if (!closed) { mouseDown = false; finishingStroke = false; recovering = false; invalidateFrame() }
            }
            true
        } catch (failure: Throwable) {
            VtLog.e("render", "восстановление D3D11 не удалось: ${diagnosticDetail(failure)}")
            logPreviewRelatedFailures(failure)
            publishRendererFailure("Context recovery failed: ${diagnosticDetail(failure)}")
            false
        }
    }

    internal fun injectContextLossForSmoke() {
        check(SwingUtilities.isEventDispatchThread())
        worker.execute {
            NativeSmoke.injectContextLossForSmoke(host)
            SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
        }
    }

    /** Test-only failure after closing the old host; never represents a real driver failure. */
    internal fun injectFailedRecoveryForSmoke() {
        check(SwingUtilities.isEventDispatchThread())
        worker.execute {
            failRecoveryForSmoke = true
            NativeSmoke.injectContextLossForSmoke(host)
            SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
        }
    }

    fun setPlaying(value: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        playing = value
        if (!value) timer.stop() else invalidateFrame()
    }

    // Call on EDT whenever editor state, viewport or display scale changes.
    fun invalidateFrame() {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed) return
        // Смена кадра при активном инструменте: источник превью принадлежал прошлому кадру
        // (другой cel) — переснимаем его, иначе превью показывает чужие пиксели.
        if ((editTool == EditTool.MESH || editTool == EditTool.WARP) &&
            (gridLayer != inputPreviewLayer(latestLayerPanel)?.id || gridFrame != (latestTimelineSnapshot?.activeIndex ?: 0))) {
            prepareAutoGrid()
        }
        if (editTool != null && editSource != null) {
            val frameIndex = latestTimelineSnapshot?.activeIndex ?: 0
            val layerId = inputPreviewLayer(latestLayerPanel)?.id ?: -1
            if (deformSourceFrame != frameIndex || (layerId >= 0 && layerId != deformLayerId)) {
                VtLog.i(
                    "deform",
                    "источник превью переснимается: кадр $frameIndex (был $deformSourceFrame), " +
                        "слой $layerId (был $deformLayerId)",
                )
                deformSource = null
                refreshDeformSource()
            }
        }
        // Документ изменился — в режиме правки это единственный повод пересчитать полный кадр.
        editComposeRequested = true
        dirty = true
        requestFrame()
    }

    /**
     * Спринт 31: полная пересборка композита всех слоёв после деформации.
     *
     * Запекание меняет пиксели **одного** слоя, а на экране остаётся старый базовый кадр — из-за
     * этого активный слой «плыл» поверх прежнего фона. Здесь кадр пересобирается целиком (все
     * слои, альфа и границы холста), а прямой вывод возвращается сразу, если инструмент уже
     * выключен — без таймера повтора.
     */
    internal fun refreshComposite(reason: String) {
        check(SwingUtilities.isEventDispatchThread())
        composeCount++
        editComposeRequested = true
        dirty = true
        requestFrame()
        if (editTool == null) {
            presentRetryAt = 0L
            worker.execute {
                if (!closed && !failed && host != 0L && !presentMode && presentSwapsEnabled && presentHwnd != 0L) {
                    attachPresentNow(reason)
                }
            }
        }
        VtLog.i("deform", "композит пересобран: $reason (present=${presentMode || !presentSwapsEnabled})")
    }

    /** Единственный вход «документ/ключи изменились» для режима правки (коммит, undo, смена кадра). */
    internal fun requestEditCompose() {
        editComposeRequested = true
        dirty = true
        canvas.repaint()
        requestFrame()
    }

    /** В работе ли сейчас дёшевая пере-презентация кадра (не даём копить задачи в очереди). */
    private val interactivePresentPending = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Серия жестов, в которой быстрый путь уже отвалился: не повторяем ошибку каждый пиксель. */
    @Volatile private var interactivePresentBroken = false

    /**
     * EDT: стартовый экран показан/скрыт.
     *
     * Пока он показан, превью не заказывает кадры и не презентует их (см.
     * [startScreenCovered]). Когда экран скрывается — кадр заказывается сразу, поэтому
     * первый кадр приходит тем же путём, что и при открытии проекта.
     */
    fun setStartScreenCovered(covered: Boolean) {
        check(SwingUtilities.isEventDispatchThread()) { "стартовый экран переключается только на EDT" }
        if (closed || startScreenCovered == covered) return
        startScreenCovered = covered
        VtLog.i("startup", if (covered) {
            "стартовый экран: кадры превью приостановлены (GPU не конкурирует с окном)"
        } else {
            "стартовый экран закрыт: заказываю первый кадр превью"
        })
        if (covered) {
            resizePulse.stop()
            resizeRetry?.stop()
            timer.stop()
        } else {
            dirty = true
            invalidateFrame()
        }
    }

    /**
     * Пере-презентация готового кадра во время перетаскивания/ресайза: одна [Present] на
     * рабочем потоке, ноль аллокаций, ноль копий. Именно она держит картинку «живой», пока
     * Windows крутит модальный цикл перемещения окна.
     */
    internal fun presentCachedForInteraction() {
        // Без готового кадра показывать нечего: на старте back buffer ещё не инициализирован,
        // и повторный Present выводил на экран мусор (сплошной жёлтый холст).
        if (startScreenCovered) return
        if (!presentMode || frame == null || interactivePresentBroken || closed || failed) return
        if (!interactivePresentPending.compareAndSet(false, true)) return
        worker.execute {
            try {
                if (!closed && !failed && !startScreenCovered && presentMode && host != 0L) {
                    noteD3DAccess("present-stretched")
                    val ok = runCatching { NativeSmoke.presentInteractiveFrame(host) }.getOrDefault(false)
                    if (!ok) {
                        interactivePresentBroken = true
                        VtLog.w("render", "быстрая презентация при ресайзе недоступна — обычный путь")
                        SwingUtilities.invokeLater { if (!closed && !failed) invalidateFrame() }
                    }
                }
            } finally {
                interactivePresentPending.set(false)
            }
        }
    }

    /**
     * Учёт обращений к нативному D3D-хосту: swapchain, ResizeBuffers и Present принадлежат
     * только рендер-потоку. Нарушение не «подавляется», а видно в счётчике и логе — по нему
     * ловится регрессия «EDT занят >1.5 c» при перетаскивании окна.
     */
    private fun noteD3DAccess(call: String) {
        if (renderThreadGuard.record(call)) return
        if (renderThreadGuard.shouldLog(System.nanoTime())) {
            VtLog.w("render", "D3D-хост вызван не с рендер-потока: ${renderThreadGuard.lastOffender} " +
                "(${renderThreadGuard.diagnostics()}) — кадр обязан идти из vibetoon-render")
        }
    }

    /** Диагностика единого хоста: кто и откуда трогал D3D (строка для статуса и лога). */
    internal fun hostAccessDiagnostics(): String = renderThreadGuard.diagnostics()

    /** EDT: повторный запрос кадра после паузы в ресайзе (окно перестало менять размер). */
    private fun scheduleResizeRetry() {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed) return
        val timer = resizeRetry ?: javax.swing.Timer(RESIZE_RETRY_MILLIS) { event ->
            (event.source as? javax.swing.Timer)?.stop()
            dirty = true
            requestFrame()
        }.apply {
            isRepeats = false
            resizeRetry = this
        }
        timer.restart()
    }

    /** Рабочий поток: правка содержимого делает кэшированные кадры воспроизведения недействительными. */
    private fun invalidatePlaybackCache() {
        contentRevision++
        playFrameCache.invalidateAll()
    }

    private fun requestFrame() {
        // Стартовый экран закрывает холст целиком: рисовать и презентовать нечего, а Present
        // с рабочего потока в это время только мешает — он конкурирует с окном Compose за
        // GPU/очередь драйвера, и во время перетаскивания окна EDT стоял в Skiko-`flush`
        // (в журнале «EDT занят >1.5 c» + «4 c без первого кадра»). Кадр приходит ровно тем
        // же путём, что и в открытом проекте, — когда холст становится видимым.
        if (startScreenCovered) return
        // Спринт 33: пока Windows двигает окно (WM_ENTERSIZEMOVE…WM_EXITSIZEMOVE), кадры не
        // считаются вовсе — ни композиция, ни Present. Раньше каждый пиксель жеста заказывал
        // кадр, и EDT стоял в очереди презентации; после жеста кадр приходит один раз
        // (`invalidateFrame` на WM_EXITSIZEMOVE).
        if (WindowGestureState.active) {
            frameDeferredDuringWindowGesture = true
            return
        }
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        if (closed || failed || busy || !dirty || compW <= 0 || compH <= 0) return
        // Sprint 29-fix: в режиме правки базовый кадр считается по требованию, а не на каждый
        // тик таймера и движение мыши. Оверлей рамки/сетки живёт на AWT-слое
        // (`canvas.repaint()`), а полная CPU-композиция с readback — это и было 2.6 кадра/с.
        if (!presentMode && editTool != null && frame != null) {
            if (!editComposeRequested) {
                // Ни пересчёта, ни лишней перерисовки: оверлей уже перерисован жестом мыши.
                return
            }
            val sinceCompose = (System.currentTimeMillis() - lastComposeAtMs).coerceAtLeast(0L)
            if (!EditModePolicy.shouldCompose(true, true, sinceCompose)) {
                // У холста нет постоянного тика. Повторяем только отложенный базовый кадр.
                if (!editComposeRetry.isRunning) {
                    editComposeRetry.initialDelay = (EditModePolicy.EDIT_COMPOSE_MIN_INTERVAL_MS - sinceCompose).toInt()
                    editComposeRetry.start()
                }
                canvas.repaint()
                return
            }
        }
        val nowNanos = System.nanoTime()
        val sizeChanged = compW != lastCompWidth || compH != lastCompHeight
        if (sizeChanged) {
            lastCompWidth = compW
            lastCompHeight = compH
            lastSizeChangeNanos = nowNanos
        }
        // Политика перетаскивания/ресайза: во время жеста не пересчитываем сцену и не трогаем
        // D3D-ресурсы, а пере-презентуем готовый кадр (растягивает DXGI). Полный кадр —
        // когда размер устоялся, но не позже потолка ResizeSmoothing.MAX_DEFER_MILLIS.
        when (ResizeSmoothing.decide(
            nowNanos = nowNanos,
            lastSizeChangeNanos = lastSizeChangeNanos,
            gestureStartNanos = interactionStartNanos,
            interactiveUntilNanos = interactionUntilNanos,
            presentMode = presentMode,
            hasFrame = frame != null,
            sizeChanged = sizeChanged,
        )) {
            ResizeSmoothing.Action.PRESENT_CACHED -> {
                // Ни busy, ни dirty не трогаем: кадр считается «уже показанным».
                presentCachedForInteraction()
                scheduleResizeRetry()
                return
            }
            ResizeSmoothing.Action.DEFER -> {
                // Жест идёт, размер ещё прыгает: кадр не отбрасываем, повторим позже.
                scheduleResizeRetry()
                return
            }
            ResizeSmoothing.Action.RENDER -> {
                // Если полный кадр всё же сделан посреди жеста (сработал потолок ожидания),
                // начинаем новый отрезок откладывания: иначе каждый следующий WM_SIZE снова
                // тянул бы тяжёлый ресайз.
                if (nowNanos < interactionUntilNanos) interactionStartNanos = nowNanos
            }
        }
        editComposeRequested = false
        dirty = false
        busy = true
        busySinceNanos = System.nanoTime()
        // Размер считаем «устоявшимся», только если он не менялся ~120 мс.
        val sizeSettled = ResizeSmoothing.millisBetween(lastSizeChangeNanos, nowNanos) >=
            ResizeSmoothing.SETTLE_MILLIS
        val transform = (canvas.graphicsConfiguration ?: graphicsConfiguration)?.defaultTransform
        // Play Resolution: во время воспроизведения кадр считается в понижённом разрешении,
        // на паузе сразу возвращается полное качество (масштаб 1.0).
        val playScale = if (timelinePlaybackActive && !triangle) playResolution.scale else 1.0f
        // 8192 — лимит превью-поверхности хоста (валидируется на native стороне).
        val pixelWidth = DpiViewport.physicalPixels(compW, transform?.scaleX ?: 1.0, playScale)
        val pixelHeight = DpiViewport.physicalPixels(compH, transform?.scaleY ?: 1.0, playScale)
        // Кадр обязан совпадать по размеру с нативным вьюпортом. Иначе координаты мыши
        // (component -> frame -> layer) считаются по устаревшему размеру, и штрих уезжает
        // от курсора — именно это и наблюдалось после ресайза окна.
        val currentFrame = frame
        if (currentFrame != null && (currentFrame.width != pixelWidth || currentFrame.height != pixelHeight) &&
            sizeSettled) {
            // Гасим устаревший кадр только когда размер устоялся: раньше это происходило на каждом
            // пикселе ресайза, и холст мигал чёрным. Пока тянут — старый кадр честно растягивается.
            frame = null
            paintedOnionImages = OnionImages()
        }
        val angle = (System.nanoTime() / 1_000_000_000.0).toFloat()
        worker.execute {
            if (workerTerminalFailure) return@execute
            val started = System.nanoTime()
            taskName = "render"
            taskStartedAt = started
            frameStep = "подготовка"
            // Отложенный снимок штриха (Undo-патч): один такт опроса на кадре — как
            // дополнительный триггер. Основной — таймер на EDT (см. startPatchPollTimer):
            // без него ожидание зависело бы от того, закажут ли ещё один кадр.
            pollPatchOnce()
            if (forceHostRecreate) {
                forceHostRecreate = false
                val old = host
                host = 0L
                hostReady = false
                if (old != 0L) runCatching { NativeSmoke.closeHost(old) }
                uploadedLayerGenerations.clear()
                uploadedCelBuffers.clear()
                onionBuiltRevision = -1
                hostWidth = 0
                hostHeight = 0
                cameraDirty = true
                VtLog.i("render", "пересоздание хоста по запросу «перезапустить превью»")
            }
            val closeTracker = PsdCloseTracker()
            try {
                if (fxActive) {
                    session?.setFxStack(fxStack)
                    if (presentMode) dropPresentMode(host, "активен FX-стек, кадр считается FxPixelBaker", penalize = false)
                    presentSwapsEnabled = false
                } else {
                    presentSwapsEnabled = EditModePolicy.usePresentPath(editTool != null, presentAllowed, gpuOverlayAvailable)
                }
                session?.setSymbols(symbols)
                if (host == 0L) {
                    hostWidth = pixelWidth; hostHeight = pixelHeight
                    val hostStartedAt = System.nanoTime()
                    VtLog.i("render", "создаём нативный хост ${pixelWidth}x$pixelHeight")
                    host = if (triangle) NativeSmoke.createTriangleHost(pixelWidth, pixelHeight) else NativeSmoke.createHost(pixelWidth, pixelHeight)
                    applyPressureResponse(host)
                    hostReady = true
                    VtLog.i("render", "хост создан за ${(System.nanoTime() - hostStartedAt) / 1_000_000} ms (host=$host)")
                    val psd = activePsdPath
                    if (psd != null) {
                        val loaded = loadPsdEditableSession(psd, layerIndex, layerState, closeTracker)
                        originalPsdBaseline = layerState.layers.toList()
                        session = loaded
                        loaded.setFxStack(fxStack)
                        loaded.setSymbols(symbols)
                        syncSessionToHost(loaded, reloadAllTextures = true)
                        publishLayers(LayerPanelState.from(layerState))
                        publishStrokeAvailability()
                    } else if (session != null && !triangle) {
                        // Хост пересоздан (например, после сбоя кадра): документ в модели
                        // остаётся открытым, текстуры загружаются заново. Раньше в этом
                        // случае холст был пустым и оставался только «создать новый проект».
                        checkNotNull(session).setFxStack(fxStack)
                        checkNotNull(session).setSymbols(symbols)
                        syncSessionToHost(checkNotNull(session), reloadAllTextures = true)
                        publishLayers(LayerPanelState.from(layerState))
                        publishStrokeAvailability()
                    } else if (enableStarterCanvas && !triangle) {
                        val starter = EditableSessionModel.starter()
                        session = starter
                        syncSessionToHost(starter, reloadAllTextures = true)
                        publishLayers(LayerPanelState.from(layerState))
                        publishStrokeAvailability()
                    }
                    cameraDirty = true
                    // Привязываем окно только когда кадр уже есть: на самом первом кадре
                    // CPU-буфера ещё нет, и present-путь приходилось отключать сразу же
                    // после привязки — приложение стартовало на медленном AWT-кадре.
                    if (!triangle && presentHwnd != 0L && presentSwapsEnabled && (frame != null || framesCompleted > 0)) {
                        // Режим окна: кадр уходит на экран без чтения пикселей в CPU.
                        presentMode = runCatching {
                            // Привязка swapchain к окну — тот же поток, что и Present.
                            noteD3DAccess("attach")
                            NativeSmoke.attachPresentSurface(host, presentHwnd)
                        }.getOrDefault(false)
                        if (presentMode) {
                            presentRetryDelayMs = 2_000L
                        } else {
                            dropPresentMode(host, "привязка окна при открытии документа")
                        }
                    }
                } else if (hostWidth != pixelWidth || hostHeight != pixelHeight) {
                    if (!sizeSettled) {
                        // Окно тянут: не трогаем D3D-ресурсы, пока размер не остановится.
                        SwingUtilities.invokeLater {
                            if (!closed && !failed) {
                                busy = false
                                scheduleResizeRetry()
                            }
                        }
                        return@execute
                    }
                    // ResizeBuffers на «живой» привязанной поверхности — это crash внутри
                    // d3d11.dll (EXCEPTION_ACCESS_VIOLATION в resizeHost). Сначала отцепляем
                    // present-путь, потом меняем размер и привязываем обратно.
                    val hadPresent = presentMode
                    if (hadPresent) runCatching { NativeSmoke.detachPresentSurface(host) }
                    noteD3DAccess("resize")
                    val resized = runCatching { NativeSmoke.resizeHost(host, pixelWidth, pixelHeight) }
                    if (hadPresent && resized.isSuccess) {
                        // Привязка swapchain к окну — тот же поток, что и Present.
                        noteD3DAccess("attach")
                        presentMode = runCatching { NativeSmoke.attachPresentSurface(host, presentHwnd) }
                            .getOrDefault(false)
                        if (presentMode) presentRetryDelayMs = 2_000L else dropPresentMode(host, "привязка окна после resize")
                    }
                    if (resized.isFailure) {
                        dropPresentMode(host, "resize буферов")
                        frame = null
                        NativeSmoke.resizeHost(host, pixelWidth, pixelHeight)
                    }
                    hostWidth = pixelWidth; hostHeight = pixelHeight
                }
                // Повторная привязка окна после сбоя present-пути. Без неё приложение до
                // перезапуска оставалось на медленном CPU-кадре — это и есть «рисование 2 fps».
                if (!triangle && !presentMode && presentSwapsEnabled && presentHwnd != 0L && host != 0L &&
                    sizeSettled && System.nanoTime() >= presentRetryAt && (frame != null || framesCompleted > 0)
                ) {
                    // Привязка swapchain к окну — тот же поток, что и Present.
                    noteD3DAccess("attach")
                    presentMode = runCatching { NativeSmoke.attachPresentSurface(host, presentHwnd) }
                        .getOrDefault(false)
                    if (presentMode) {
                        presentRetryDelayMs = 2_000L
                        presentRetryAttempts = 0
                        presentRetryExhaustedLogged = false
                        hostWidth = pixelWidth
                        hostHeight = pixelHeight
                        VtLog.i("render", "present-путь восстановлен: кадр снова уходит в окно напрямую")
                    } else {
                        dropPresentMode(host, "повторная привязка окна не удалась")
                    }
                }
                // Кэш кадров воспроизведения: кадр, уже посчитанный при этой ревизии содержимого и
                // в этом размере, публикуется без обращения к GPU (цикл Play не пересобирает кадры).
                val cacheKeyFrame = session?.activeFramePosition ?: -1
                val cacheActive = timelinePlaybackActive && !triangle && !presentMode && cacheKeyFrame >= 0
                if (cacheActive) {
                    val cached = playFrameCache.get(cacheKeyFrame, contentRevision, pixelWidth, pixelHeight)
                    if (cached != null) {
                        val overlayBase = if (editTool != null && !presentMode) {
                            overlayScaled(cached, EDIT_BASE_MAX_WIDTH)
                        } else {
                            null
                        }
                        val cachedSignature = NativeSmoke.frameHash(host)
                        SwingUtilities.invokeLater {
                            if (!closed && !failed) {
                                busy = false
                                frame = cached
                                editBaseImage = overlayBase
                                frameSignature = cachedSignature
                                framesCompleted++
                                noteFrameForFpsLog()
                                canvas.repaint()
                                if (dirty) requestFrame()
                            }
                        }
                        return@execute
                    }
                }
                if (cameraDirty) {
                    // The triangle diagnostic host has no scene renderer, so camera sync only applies to
                    // the interactive preview.
                    if (!triangle) {
                        frameStep = "камера"
                        // «Cannot update camera during stroke» — штатный отказ, когда камера
                        // меняется во время незакрытого штриха. Раньше он валил весь кадр
                        // и вместе с ним present-путь, а приложение замирало.
                        val applied = runCatching {
                            NativeSmoke.setCameraView(host, cameraZoom, cameraPanX, cameraPanY, cameraRotationDeg, cameraFlipX, cameraFlipY)
                        }
                        if (applied.isFailure) {
                            if (frameFailures == 0) {
                                VtLog.i("render", "камера не применилась (${applied.exceptionOrNull()?.message}) — повторю на следующем кадре")
                            }
                        } else {
                            cameraDirty = false
                        }
                    } else {
                        cameraDirty = false
                    }
                }
                val onionPlan = onionSettings.slots
                session?.setFxStack(fxStack)
                session?.setSymbols(symbols)
                val drawOnion = onionSettings.enabled && onionPlan.isNotEmpty() && !timelinePlaybackActive &&
                    !isolateSelectedLayer
                if (drawOnion) {
                    frameStep = "калька"
                    val revision = onionRevision.get()
                    if (onionBuiltRevision != revision) {
                        val active = session
                        val rendered = runCatching {
                            if (active != null && !triangle) {
                                // До пяти кадров в каждую сторону: каждый сосед композитится один раз
                                // и сразу уходит в свой слот рендерера со своим тинтом и затуханием.
                                val built = ArrayList<OnionSlotImage>(onionPlan.size)
                                for ((offset, frameIndex) in active.onionReferenceSlots(
                                    onionSettings.before,
                                    onionSettings.after,
                                    onionSettings.keyframesOnly,
                                )) {
                                    built.add(OnionSlotImage(offset, active.renderExportFrame(frameIndex)))
                                }
                                built
                            } else emptyList()
                        }
                        // Publish the whole set together. If composition fails transiently, retain the
                        // last complete set rather than flashing a missing onion on stroke/frame changes.
                        val built = rendered.getOrNull()
                        if (built != null) {
                            onionBuiltRevision = revision
                            onionImages = OnionImages(uploadOnionFrames(host, built))
                        }
                    }
                } else if (onionImages.count > 0) {
                    onionImages = OnionImages()
                    onionBuiltRevision = -1 // Rebuild when playback ends or the project tab returns.
                    NativeSmoke.clearOnionFrames(host)
                }
                // Кадр приходит прямым буфером: копии пикселей в int[] больше нет.
                if (presentMode) {
                    frameStep = "present"
                    // Кадр рисуется и сразу уходит в окно; пиксели в JVM не копируются.
                    // Прицел применяется на рабочем потоке прямо перед презентацией:
                    // снимок с EDT не гоняется с Present.
                    applyRingOnWorker(host)
                    noteD3DAccess("present")
                    NativeSmoke.renderHostPresented(host)
                    // Рендерер мог отцепить поверхность (например, после сбоя ResizeBuffers):
                    // тогда переходим на AWT-кадр, иначе окно осталось бы чёрным.
                    if (!NativeSmoke.presentsToWindow(host)) {
                        dropPresentMode(host, "поверхность окна отвалилась")
                        SwingUtilities.invokeLater {
                            if (!closed) {
                                frame = null
                                hostWidth = 0
                                hostHeight = 0
                                busy = false
                                invalidateFrame()
                            }
                        }
                        return@execute
                    }
                }
                var needsMore = false
                val image: BufferedImage? = if (triangle) {
                    val data = NativeSmoke.renderTriangleHost(host, angle)
                    check(data.size == pixelWidth * pixelHeight + 1) { "Invalid JNI frame length" }
                    needsMore = data.last() != 0
                    argbFrameImage(data, pixelWidth, pixelHeight)
                } else if (presentMode) {
                    // В режиме окна пиксели нужны только для размеров кадра (координаты
                    // мыши, рамка, преобразования): берём их один раз, дальше не читаем.
                    // Сразу после ресайза нативный CPU-буфер может быть ещё пуст — это
                    // не повод уходить с прямого вывода (именно из-за этого приложение
                    // после каждого ресайза падало на CPU-кадр 0,5 кадра/с). Экран и так
                    // показывает кадр из GPU, а размеры придут со следующим кадром.
                    frame ?: runCatching {
                        frameImage(NativeSmoke.renderHostDirect(host), pixelWidth, pixelHeight)
                    }.getOrNull()
                } else if (fxActive) {
                    frameStep = "FX через FxPixelBaker"
                    val baked = session?.renderExportFrame(session?.activeFramePosition ?: 0)
                    if (baked != null) {
                        frame = baked
                        baked
                    } else {
                        awtFrames.update(NativeSmoke.renderHostDirect(host), pixelWidth, pixelHeight, retained = cacheActive)
                    }
                } else {
                    frameStep = "кадр через CPU"
                    awtFrames.update(NativeSmoke.renderHostDirect(host), pixelWidth, pixelHeight, retained = cacheActive)
                }
                val signature = if (presentMode) 0L else NativeSmoke.frameHash(host)
                // Раз в секунду забираем статистику кадра: она объясняет просадки FPS.
                if (started - lastFrameStatsNanos > 1_000_000_000L) {
                    lastFrameStatsNanos = started
                    lastFrameStats = runCatching { NativeSmoke.renderStats(host) }.getOrDefault("")
                }
                if (cacheActive && image != null) {
                    playFrameCache.put(cacheKeyFrame, contentRevision, pixelWidth, pixelHeight, image)
                }
                // Калька рисуется видеокартой под слоями: AWT-оверлей больше не нужен.
                val onionsForFrame = OnionImages()
                val elapsed = (System.nanoTime() - started) / 1_000_000.0
                // Окно привязывается сразу после первого кадра: до него в CPU-буфере нет
                // картинки, и present-путь приходилось выключать в тот же момент (старт
                // выглядел как «рендер жутко лагает» на медленном AWT-кадре).
                if (!presentMode && !triangle && presentHwnd != 0L && presentSwapsEnabled && framesCompleted == 0) {
                    // Привязка swapchain к окну — тот же поток, что и Present.
                    noteD3DAccess("attach")
                    val attached = runCatching { NativeSmoke.attachPresentSurface(host, presentHwnd) }.getOrDefault(false)
                    if (attached) {
                        presentMode = true
                        presentRetryDelayMs = 2_000L
                        presentRetryAttempts = 0
                        presentRetryExhaustedLogged = false
                        hostWidth = pixelWidth
                        hostHeight = pixelHeight
                        VtLog.i("render", "прямой вывод подключён после первого кадра")
                        SwingUtilities.invokeLater { if (!closed && !failed) { dirty = true; requestFrame() } }
                    } else {
                        dropPresentMode(host, "привязка окна после первого кадра")
                    }
                }
                refreshHostCounters()
                // Режим правки: AWT рисует уменьшенную копию кадра (см. `paintPreview`),
                // поэтому масштабирование делается здесь, на рабочем потоке, и один раз.
                val overlayBase = if (editTool != null && !presentMode) {
                    overlayScaled(image, EDIT_BASE_MAX_WIDTH)
                } else {
                    null
                }
                SwingUtilities.invokeLater {
                    if (!closed && !failed) {
                        busy = false
                        frame = image
                        editBaseImage = overlayBase
                        lastComposeAtMs = System.currentTimeMillis()
                        paintedOnionImages = onionsForFrame
                        frameSignature = signature
                        framesCompleted++
                        if (frameFailures != 0 || frameSafeModeTried) {
                            VtLog.i("render", "кадр снова считается нормально (было $frameFailures сбоев подряд, " +
                                "безопасный режим=$frameSafeModeTried)")
                            frameFailures = 0
                        }
                        if (frameSafeModeTried) {
                            // Кадр пошёл — снова разрешаем прямую презентацию: она вернётся
                            // сама по таймеру повтора.
                            frameSafeModeTried = false
                            presentSwapsEnabled = presentAllowed
                            presentRetryAt = System.nanoTime() + 1_000_000_000L
                        }
                        frameStep = ""
                        noteFrameForFpsLog()
                        if (framesCompleted == 1) {
                            VtLog.i("render", "первый кадр готов за ${(System.nanoTime() - started) / 1_000_000} ms " +
                                "(${image?.width ?: pixelWidth}x${image?.height ?: pixelHeight}, present=$presentMode)")
                        }
                        message = if (triangle) {
                            samples.addLast(elapsed)
                            if (samples.size > 120) samples.removeFirst()
                            val sorted = samples.sorted()
                            val p95 = sorted[((sorted.size * 95 + 99) / 100 - 1).coerceAtLeast(0)]
                            "CPU frame/readback p95: ${"%.1f".format(p95)} ms (${samples.size} samples)"
                        } else ""
                        if (editTool != null && presentMode) requestEditOverlay() else canvas.repaint()
                        if (dirty) requestFrame()
                        else if (needsMore || (triangle && playing)) timer.restart()
                    }
                }
            } catch (e: Throwable) {
                logPreviewRelatedFailures(e)
                // Раньше здесь оставалось только имя класса исключения, и по логу нельзя было
                // понять, что именно случилось: «IllegalStateException» без текста и места.
                val detail = "${e.javaClass.simpleName}: ${diagnosticText(e.message)}"
                VtLog.e("render", "кадр упал на шаге «${frameStep.ifEmpty { "подготовка" }}»: $detail", e)
                if (presentMode) {
                    // Отказ present-пути не должен уносить сессию: возвращаемся на AWT-кадр.
                    dropPresentMode(host, "исключение при кадре (шаг «${frameStep.ifEmpty { "подготовка" }}»): $detail")
                    frame = null
                }
                val closeFailure = psdCloseFailureDetail(closeTracker, e)
                if (closeFailure != null) { publishRendererFailure(closeFailure); return@execute }
                if (recoverAfterLoss(e)) {
                    SwingUtilities.invokeLater { if (!closed) { busy = false; invalidateFrame() } }
                    return@execute
                }
                if (isPreviewContextLoss(e)) return@execute
                // Мягкое восстановление: снимаем «busy» и повторяем кадр. Только третье
                // подряд исключение закрывает превью — раньше первое же делало это,
                // холст замирал и управление пропадало до создания нового проекта.
                frameFailures++
                if (frameFailures <= MAX_FRAME_SOFT_RETRIES) {
                    VtLog.w("render", "мягкое восстановление кадра #$frameFailures: " +
                        "сбрасываю кадр и повторяю (шаг «${frameStep.ifEmpty { "подготовка" }}»)")
                    // Второй сбой подряд: хост мог остаться в полусломанном состоянии
                    // (потерянная поверхность, залипший stroke). Пересоздаём его, сохраняя
                    // документ и правки в модели, — перезапуск приложения больше не нужен.
                    if (frameFailures >= 2) rebuildHostKeepingSession(pixelWidth, pixelHeight)
                    SwingUtilities.invokeLater {
                        if (!closed && !failed) {
                            busy = false
                            dirty = true
                            invalidateFrame()
                        }
                    }
                    return@execute
                }
                if (!frameSafeModeTried) {
                    // Последняя попытка оживить холст своими силами: полностью убираем
                    // present-путь и пересоздаём хост. Медленнее, но приложение живёт.
                    frameSafeModeTried = true
                    frameFailures = 0
                    VtLog.w("render", "кадр падает повторно — перехожу на безопасный режим (только CPU-кадры)")
                    presentMode = false
                    presentSwapsEnabled = false
                    rebuildHostKeepingSession(pixelWidth, pixelHeight)
                    SwingUtilities.invokeLater {
                        if (!closed && !failed) {
                            busy = false
                            dirty = true
                            invalidateFrame()
                        }
                    }
                    return@execute
                }
                VtLog.e("render", "кадр падает подряд $frameFailures раз — превью останавливается", e)
                publishRendererFailure(diagnosticDetail(e))
            } finally {
                taskStartedAt = 0L
                taskName = ""
            }
        }
    }

    /**
     * Worker only: раскладывает соседние кадры по слотам кальки. Слот, смещение, тинт и
     * прозрачность берутся из [OnionSkinSettings.slots]: дальние кадры бледнее, у прошлых
     * и будущих кадров разные тинты.
     */
    private fun uploadOnionFrames(host: Long, images: List<OnionSlotImage>): Int {
        // Во время штриха текстуры кальки не трогаем: хост это запрещает, а повторная
        // попытка случится на следующем пересчёте revision.
        if (strokePending() || host == 0L) return 0
        val byOffset = images.associateBy { it.offset }
        var uploaded = 0
        for (plan in onionSettings.slots) {
            val slotImage = byOffset[plan.offset] ?: continue
            if (uploadOnionFrame(host, plan.slot, slotImage.image, plan.tint, plan.alpha)) uploaded++
        }
        return uploaded
    }

    private fun uploadOnionFrame(host: Long, slot: Int, image: BufferedImage?, tint: Int, alpha: Float): Boolean {
        if (image == null || host == 0L) return false
        if (!onionFrameFits(image.width, image.height)) return false
        val buffer = rgbaBytes(image)
        // Калька — украшение предпросмотра: её ошибка не должна ронять кадр.
        return try {
            sendOnionFrame(host, slot, image, buffer, tint, alpha)
            true
        } catch (failure: Throwable) {
            System.err.println("Onion frame ${slot} skipped: ${failure.javaClass.simpleName}: ${failure.message}")
            false
        }
    }

    private fun sendOnionFrame(
        host: Long,
        slot: Int,
        image: BufferedImage,
        buffer: java.nio.ByteBuffer,
        tint: Int,
        alpha: Float,
    ) {
        NativeSmoke.uploadOnionFrame(
            host, slot, image.width, image.height, buffer, image.width * 4,
            ((tint shr 16) and 0xFF) / 255f,
            ((tint shr 8) and 0xFF) / 255f,
            (tint and 0xFF) / 255f,
            alpha.coerceIn(0f, 1f),
        )
    }

    private fun projectToComponentTransform(frameImage: BufferedImage, targetW: Int, targetH: Int): AffineTransform? {
        val canvasW = activeCanvasWidth
        val canvasH = activeCanvasHeight
        if (canvasW <= 0 || canvasH <= 0 || frameImage.width <= 0 || frameImage.height <= 0 || targetW <= 0 || targetH <= 0) return null
        val fit = 0.95 * kotlin.math.min(frameImage.width.toDouble() / canvasW, frameImage.height.toDouble() / canvasH)
        val ox = (frameImage.width - canvasW * fit) * 0.5
        val oy = (frameImage.height - canvasH * fit) * 0.5
        val cx = frameImage.width * 0.5
        val cy = frameImage.height * 0.5
        val theta = cameraRotationDeg.toDouble() * 0.017453292519943295
        val c = kotlin.math.cos(theta); val s = kotlin.math.sin(theta)
        val sx = if (cameraFlipX) -1.0 else 1.0
        val sy = if (cameraFlipY) -1.0 else 1.0
        val a00 = c * sx; val a01 = -s * sy
        val a10 = s * sx; val a11 = c * sy
        val tx = cx + cameraZoom * (a00 * (ox - cx) + a01 * (oy - cy)) + cameraPanX
        val ty = cy + cameraZoom * (a10 * (ox - cx) + a11 * (oy - cy)) + cameraPanY
        val scaleX = targetW.toDouble() / frameImage.width
        val scaleY = targetH.toDouble() / frameImage.height
        return AffineTransform(
            scaleX * cameraZoom * fit * a00,
            scaleY * cameraZoom * fit * a10,
            scaleX * cameraZoom * fit * a01,
            scaleY * cameraZoom * fit * a11,
            scaleX * tx,
            scaleY * ty,
        )
    }

    /**
     * Кольцо курсора кисти в режиме окна рисует D3D в back buffer: AWT больше не владеет
     * пикселями холста, поэтому кольцо уходит в нативный рендерер теми же координатами
     * вьюпорта, что и раньше использовались для AWT-отрисовки.
     */
    private fun pushCursorRing() {
        val handle = host
        if (!presentMode || handle == 0L) return
        if (!ringWanted()) {
            publishRing(false, 0f, 0f, 0f, 0f)
            return
        }
        val image = frame ?: return
        val targetW = canvas.width.takeIf { it > 0 } ?: width
        val targetH = canvas.height.takeIf { it > 0 } ?: height
        if (targetW <= 0 || targetH <= 0) return
        val layer = inputPreviewLayer(latestLayerPanel) ?: return
        if (studioTool.strokeTool == null) {
            publishRing(false, 0f, 0f, 0f, 0f)
            return
        }
        val radius = previewScreenBrushRadius(
            brushRadius, targetW, targetH, image.width, image.height,
            if (compositeSession) activeCanvasWidth else layer.width,
            if (compositeSession) activeCanvasHeight else layer.height,
            cameraZoom,
        )
        // Кольцо считаем в пикселях вьюпорта (hostWidth), AWT-координаты — логические.
        val scale = if (targetW > 0) hostWidth.toFloat() / targetW else 1f
        val ringRadius = radius * scale
        // Прицел рисуется с инверсией цвета, поэтому мусорный радиус (NaN или размер,
        // посчитанный по чужим координатам) инвертировал бы весь холст. Не отправляем
        // такое значение в натив: лучше кадр без прицела, чем «жёлтый» холст.
        if (!ringRadius.isFinite() || !(cursorX * scale).isFinite() || !(cursorY * scale).isFinite() ||
            ringRadius > 8192f || ringRadius <= 0f
        ) {
            publishRing(false, 0f, 0f, 0f, 0f)
            return
        }
        publishRing(true, cursorX * scale, cursorY * scale, ringRadius, 1.5f)
    }

    private fun paintPreview(g: Graphics) {
        if (startScreenCovered) return
        if (presentMode && editTool != null) {
            requestEditOverlay()
            return
        }
        if (presentMode) {
            // Пиксели холста принадлежат swap chain'у; AWT только передаёт позицию кольца.
            // Перерисовка прицела идёт тем же путём, что и у движения мыши: копится и
            // выполняется на рабочем потоке. Без этого кольцо «замирало» до следующего кадра.
            // GDI-заливку здесь не делаем: поверх flip-модели она бессмысленна, а край окна
            // при ресайзе закрашивает нативный WM_ERASEBKGND цветом холста.
            pushCursorRing()
            redrawCursorRing()
            return
        }
        val paintStart = if (editDragging) System.nanoTime() else 0L
        if (paintStart != 0L && awtRequestedAt != 0L) gestureQueueNanos += paintStart - awtRequestedAt
        awtRequestedAt = 0L
        val fullImage = frame
        // Спринт 32.1: пока инструмент правки активен (present выключен), AWT-слою достаётся
        // уменьшенная копия кадра. Масштабирование полноразмерного 4K-кадра на каждую
        // перерисовку занимало EDT десятками миллисекунд — окно «зависало» до выхода из
        // инструмента. Кэш считается на рабочем потоке вместе с кадром.
        val image = if (editTool != null && !presentMode) (editBaseImage ?: frame) else frame
        val targetW = (canvas.width.takeIf { it > 0 } ?: width).coerceAtLeast(0)
        val targetH = (canvas.height.takeIf { it > 0 } ?: height).coerceAtLeast(0)
        // Подложка темы под кадром: пока первого кадра нет (переход на холст, смена размера),
        // видно именно её. Раньше здесь оставался светлый фон AWT — отсюда белые полосы.
        g.color = canvas.background ?: StudioWindowTheme.awtCanvasErase()
        g.fillRect(0, 0, targetW, targetH)
        if (image != null) g.drawImage(image, 0, 0, targetW, targetH, null)
        val layer = inputPreviewLayer(latestLayerPanel)
        if (ringWanted() && layer != null && targetW > 0 && targetH > 0 && fullImage != null) {
            val radius = previewScreenBrushRadius(
                brushRadius, targetW, targetH, fullImage.width, fullImage.height,
                if (compositeSession) activeCanvasWidth else layer.width,
                if (compositeSession) activeCanvasHeight else layer.height,
                cameraZoom,
            )
            val r = radius.toDouble()
            val g2 = g.create() as Graphics2D
            try {
                g2.color = Color(0, 0, 0, 190)
                g2.draw(Ellipse2D.Double(cursorX - r - 1.0, cursorY - r - 1.0, 2.0 * (r + 1.0), 2.0 * (r + 1.0)))
                g2.color = Color(255, 255, 255, 230)
                g2.draw(Ellipse2D.Double(cursorX - r, cursorY - r, 2.0 * r, 2.0 * r))
            } finally { g2.dispose() }
        }
        val overlayPaintStart = if (editTool != null) System.nanoTime() else 0L
        if (editTool != null && targetW > 0 && targetH > 0 && fullImage != null) {
            val placement = projectToComponentTransform(fullImage, targetW, targetH)
            if (placement != null) {
                val layerGraphics = g.create() as Graphics2D
                try {
                    layerGraphics.transform(placement)
                    val deform = deformPreviewImage
                    if (deform != null) deform.draw(layerGraphics)
                    else paintDeformLayerFallback(layerGraphics)
                } finally {
                    layerGraphics.dispose()
                }
            }
        }
        paintEditOverlay(g)
        if (overlayPaintStart != 0L) noteOverlayPaint(System.nanoTime() - overlayPaintStart)
        // В режиме правки полный кадр считается по требованию, поэтому частота кадров
        // композиции ничего не говорит о плавности. Здесь окно считает именно отрисовку
        // оверлея — по журналу видно, что сетка/рамка двигаются, а не «зависли».
        if (paintStart != 0L) {
            gesturePaints++
            gesturePaintNanos += System.nanoTime() - paintStart
        }
        if (editTool != null) noteFrameForFpsLog()
        if (message.isNotEmpty()) { g.color = awtColor("ForegroundNormal"); g.drawString(message, 12, 24) }
    }

    private fun LayerDeform.PlacedPreview.draw(g: Graphics) {
        g.drawImage(image, bounds.offsetX, bounds.offsetY, bounds.width, bounds.height, null)
    }

    private fun paintDeformLayerFallback(g: Graphics) {
        val source = deformSourcePreview ?: deformSource ?: return
        val bounds = deformFrame()
        g.drawImage(source, bounds.offsetX, bounds.offsetY, deformLayerWidth, deformLayerHeight, null)
        deformOverscan?.let { over ->
            overscanImage(over)?.let { g.drawImage(it, over.left, over.top, null) }
        }
    }

    @Synchronized
    private fun overscanImage(over: LayerDeform.Overscan): BufferedImage? {
        if (overscanImageSource === over) return overscanImageCache
        val image = runCatching { over.image() }.getOrNull()
        overscanImageSource = over
        overscanImageCache = image
        return image
    }

    // EDT снимает геометрию, render worker владеет текстурой и Present. В очереди максимум
    // один кадр. Пока он выводится, следующее движение меняет только состояние жеста.
    private val editBuffer = EditOverlayBuffer()
    private var overlayInFlight = false
    private var overlayRequestedAt = 0L
    private var awtRequestedAt = 0L
    @Volatile private var overlayEpoch = 0L

    internal fun requestEditOverlay() {
        if (closed || failed || startScreenCovered || editTool == null) return
        if (!presentMode) {
            if (awtRequestedAt == 0L) awtRequestedAt = System.nanoTime()
            canvas.repaint()
            return
        }
        if (overlayRequestedAt == 0L) overlayRequestedAt = System.nanoTime()
        if (overlayInFlight) return
        overlayInFlight = true
        SwingUtilities.invokeLater { submitEditOverlay() }
    }

    /** Updates the immutable FX snapshot used by both CPU preview and export. */
    internal fun setFxStack(stack: List<FxLayerSpec>) {
        check(SwingUtilities.isEventDispatchThread())
        val normalized = FxStackPolicy.normalize(stack).toList()
        if (fxStack == normalized) return
        fxStack = normalized
        session?.setFxStack(normalized)
        // The native scene has no FX pass. Active effects deliberately select the CPU frame
        // path, where the same FxPixelBaker is used by preview and export.
        presentSwapsEnabled = presentAllowed && !fxActive
        invalidateFrame()
    }

    internal fun setSymbols(value: List<SymbolSpec>) {
        check(SwingUtilities.isEventDispatchThread())
        val normalized = value.filter(SymbolLibraryPolicy::isValid).toList()
        if (symbols == normalized) return
        symbols = normalized
        session?.setSymbols(normalized)
        invalidateFrame()
    }

    private fun submitEditOverlay() {
        val requested = overlayRequestedAt
        overlayRequestedAt = 0L
        overlayInFlight = false
        if (requested == 0L || closed || failed || !presentMode || startScreenCovered) return
        val w = canvas.width
        val h = canvas.height
        if (w <= 0 || h <= 0) return
        val overlay = currentOverlay() ?: return
        val hover = editHoverTarget
        val epoch = overlayEpoch
        val gesture = gestureStartedAtNanos
        val preview = deformPreviewImage
        val pixels = if (deformHiddenLayerId >= 0 && preview == null) deformSourcePreview ?: deformSource else null
        val over = if (pixels != null) deformOverscan else null
        val placement = frame?.let { projectToComponentTransform(it, w, h) }
        val bounds = deformFrame()
        val layerW = deformLayerWidth
        val layerH = deformLayerHeight
        overlayInFlight = true
        worker.execute {
            val started = System.nanoTime()
            var uploadedAt = 0L
            var finished = 0L
            try {
                if (closed || failed || !presentMode || host == 0L || epoch != overlayEpoch || startScreenCovered) return@execute
                val buffer = editBuffer.render(w, h) { g ->
                    if (placement != null && (preview != null || pixels != null)) {
                        val original = g.transform
                        g.transform(placement)
                        if (preview != null) preview.draw(g) else {
                            g.drawImage(pixels, bounds.offsetX, bounds.offsetY, layerW, layerH, null)
                            if (over != null) overscanImage(over)?.let { g.drawImage(it, over.left, over.top, null) }
                        }
                        g.transform = original
                    }
                    drawEditOverlay(g, overlay, hover)
                }
                if (epoch != overlayEpoch) return@execute
                uploadedAt = System.nanoTime()
                NativeSmoke.setEditOverlay(host, buffer, editBuffer.width, editBuffer.height, true)
                finished = System.nanoTime()
            } catch (e: Throwable) {
                gpuOverlayAvailable = false
                dropPresentMode(host, "оверлей D3D11: ${e.message}")
                SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
            } finally {
                SwingUtilities.invokeLater {
                    overlayInFlight = false
                    if (!closed && finished != 0L && epoch == overlayEpoch) {
                        if (gesture != 0L && gesture == gestureStartedAtNanos) {
                            gesturePaints++
                            gesturePaintNanos += finished - requested
                            gestureQueueNanos += started - requested
                            gestureRasterNanos += uploadedAt - started
                            gesturePresentNanos += finished - uploadedAt
                        }
                        noteFrameForFpsLog()
                    }
                    if (overlayRequestedAt != 0L) requestEditOverlay()
                }
            }
        }
    }

    private fun currentOverlay(): EditOverlay? {
        val tool = editTool ?: return null
        val scene = editGesture.activeScene ?: currentEditScene() ?: return null
        val projection = editProjection() ?: return null
        return EditOverlayBuilder.build(
            scene = scene,
            tool = tool,
            projection = projection,
            // Во время жеста показываем превью, в покое — состояние из ключа кадра.
            liveTransform = if (editDragging) editLiveTransform else scene.transform,
            liveGrid = (if (editDragging) editLiveGrid else null) ?: scene.grid,
        )
    }

    private fun paintEditOverlay(g: Graphics) {
        drawEditOverlay(g, currentOverlay() ?: return, editHoverTarget)
    }

    private fun drawEditOverlay(g: Graphics, overlay: EditOverlay, hover: EditTarget) {
        val startedAt = System.nanoTime()
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            // Сетка: тонкие линии, узлы точками; сдвинутые узлы — акцентом.
            if (overlay.gridLines.isNotEmpty()) {
                g2.color = Color(255, 255, 255, 70)
                g2.stroke = BasicStroke(1f)
                for ((a, b) in overlay.gridLines) {
                    g2.drawLine(a.x.roundToInt(), a.y.roundToInt(), b.x.roundToInt(), b.y.roundToInt())
                }
            }
            for (node in overlay.nodes) {
                val size = if (node.moved) 4.5f else 3f
                g2.color = if (node.moved) Color(255, 138, 76) else Color(255, 255, 255, 150)
                g2.fillOval((node.point.x - size).roundToInt(), (node.point.y - size).roundToInt(), (size * 2f).roundToInt(), (size * 2f).roundToInt())
            }
            // Выделение: пунктир по контуру лассо/прямоугольника.
            if (overlay.selectionOutline.size >= 2) {
                g2.color = Color(255, 255, 255, 200)
                g2.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 4f, floatArrayOf(4f, 4f), 0f)
                for (i in 0 until overlay.selectionOutline.size - 1) {
                    val a = overlay.selectionOutline[i]
                    val b = overlay.selectionOutline[i + 1]
                    g2.drawLine(a.x.roundToInt(), a.y.roundToInt(), b.x.roundToInt(), b.y.roundToInt())
                }
            } else if (overlay.frame.size == 4) {
                g2.color = Color(255, 255, 255, 200)
                g2.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 4f, floatArrayOf(4f, 4f), 0f)
                val f = overlay.frame
                for (i in 0 until 4) {
                    val a = f[i]
                    val b = f[(i + 1) % 4]
                    g2.drawLine(a.x.roundToInt(), a.y.roundToInt(), b.x.roundToInt(), b.y.roundToInt())
                }
            }
            // Рамка (сплошная) и ручки: их и берут мышью.
            if (overlay.frame.size == 4) {
                g2.color = Color(255, 138, 76, 230)
                g2.stroke = BasicStroke(1.4f)
                val f = overlay.frame
                for (i in 0 until 4) {
                    val a = f[i]
                    val b = f[(i + 1) % 4]
                    g2.drawLine(a.x.roundToInt(), a.y.roundToInt(), b.x.roundToInt(), b.y.roundToInt())
                }
            }
            for ((handle, point) in overlay.handles) {
                val hovered = hover.hit == EditHitKind.HANDLE && hover.handle == handle
                g2.color = if (hovered) Color(255, 196, 120) else Color(255, 255, 255, 235)
                if (handle == TransformHandle.ROTATE) {
                    val r = if (hovered) 5f else 4f
                    g2.fillOval((point.x - r).roundToInt(), (point.y - r).roundToInt(), (r * 2f).roundToInt(), (r * 2f).roundToInt())
                } else {
                    val half = if (hovered) 5 else 4
                    g2.fillRect(point.x.roundToInt() - half, point.y.roundToInt() - half, half * 2, half * 2)
                    g2.color = Color(40, 40, 40, 220)
                    g2.drawRect(point.x.roundToInt() - half, point.y.roundToInt() - half, half * 2, half * 2)
                }
            }
            // Sprint 29: опорная точка трансформации — перекрестие с кольцом. Точка приходит
            // из той же сцены правки (`EditScene.pivot`), вокруг которой считается поворот,
            // поэтому маркер не может «показывать не туда».
            overlay.pivot?.let { pivot ->
                val px = pivot.x.roundToInt()
                val py = pivot.y.roundToInt()
                g2.color = Color(255, 138, 76, 240)
                g2.stroke = BasicStroke(1.5f)
                g2.drawOval(px - 5, py - 5, 10, 10)
                g2.drawLine(px - 9, py, px + 9, py)
                g2.drawLine(px, py - 9, px, py + 9)
            }
        } finally {
            g2.dispose()
            lastOverlayMillis = (System.nanoTime() - startedAt) / 1_000_000f
        }
    }

    fun close() {
        check(SwingUtilities.isEventDispatchThread())
        if (closed) return
        closed = true
        detachPointer()
        onLayersChanged = null
        onStrokeHistoryChanged = null
        onTimelineChanged = null
        timer.stop()
        resizePulse.stop()
        resizeRetry?.stop()
        editComposeRetry.stop()
        frameWatchdog.stop()
        strokeWatchdog.stop()
        ringRetryTimer?.stop()
        ringRetryTimer = null
        worker.execute {
            try { if (host != 0L) { NativeSmoke.closeHost(host); host = 0L } }
            catch (e: Throwable) { lastError = "close: ${e.message}" }
            finally { clearSessionHistoryOnWorker(); session = null; layerState.close(); closedLatch.countDown() }
        }
        worker.shutdown()
    }

    fun awaitClosed(timeoutMillis: Long): Boolean = closedLatch.await(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
}
