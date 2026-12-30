package com.vibetoon.desktop

import java.io.File

object NativeSmoke {
    private var loaded = false
    @Synchronized fun load() {
        if (loaded) return
        val directory = System.getProperty("vibetoon.native.dir")
            ?: System.getProperty("compose.application.resources.dir")
            ?: error("Set vibetoon.native.dir to the absolute native DLL directory")
        // JAWT is a dependency of the JNI DLL. A packaged headless CLI may
        // load native code before AWT has started, and the bundled runtime's
        // bin directory need not be on PATH. Load the JDK's own JAWT first.
        if (System.getProperty("os.name").startsWith("Windows")) {
            System.load(File(System.getProperty("java.home"), "bin/jawt.dll").absolutePath)
        }
        System.load(File(directory, "vibetoon_native.dll").absolutePath)
        loaded = true
    }

    external fun ping(): Int

    /**
     * Переключает консоль вывода процесса на UTF-8 (sprint 25).
     *
     * Вызывается из [VtLog.install] до создания `System.err`: раньше кодовую страницу менял
     * нативный хост при прогреве, и весь журнал после `[warmup]` печатался в «старой»
     * кодировке — то есть кракозябрами. `false` — переключить не удалось (нет консоли или
     * запрет), тогда зеркало печатается в кодировке консоли.
     */
    external fun ensureUtf8Console(): Boolean
    external fun createHost(width: Int, height: Int): Long
    external fun createTriangleHost(width: Int, height: Int): Long
    external fun renderTriangleHost(host: Long, angle: Float): IntArray
    external fun showLayer(host: Long, id: Int, width: Int, height: Int, pixels: java.nio.ByteBuffer, stride: Int)
    external fun uploadLayer(host: Long, id: Int, width: Int, height: Int, pixels: java.nio.ByteBuffer, stride: Int)
    external fun configureScene(
        host: Long, canvasWidth: Int, canvasHeight: Int,
        ops: IntArray, params: FloatArray, itemCount: Int,
        activeLayerId: Int, activeWidth: Int, activeHeight: Int,
    )
    external fun dropLayers(host: Long, ids: IntArray)
    external fun clearLayers(host: Long)
    external fun readLayerPixels(host: Long, layerId: Int): ByteArray
    external fun setPaintStyle(host: Long, r: Float, g: Float, b: Float, opacity: Float, alphaLock: Boolean)
    external fun setBrushHardness(host: Long, hardness: Float)
    external fun setCameraView(host: Long, zoom: Float, panX: Float, panY: Float, rotDeg: Float, flipX: Boolean, flipY: Boolean)
    external fun setCanvasBackground(host: Long, r: Float, g: Float, b: Float, a: Float)
    external fun sampleScreenPixel(host: Long, x: Int, y: Int): Int
    external fun resizeHost(host: Long, width: Int, height: Int)
    external fun renderHost(host: Long): IntArray
    /** Кадр без копирования: прямой буфер поверх видеопамять-читаемого кадра (RGBA8, сверху вниз). */
    external fun renderHostDirect(host: Long): java.nio.ByteBuffer
    /** Подпись содержимого кадра: сравнение «изменился/не изменился» без копий. */
    external fun frameHash(host: Long): Long

    /** Однострочная статистика последнего кадра (слои, отсечение, регион, калька, readback). */
    external fun renderStats(host: Long): String
    external fun uploadOnionFrame(host: Long, slot: Int, width: Int, height: Int, pixels: java.nio.ByteBuffer, stride: Int, tintR: Float, tintG: Float, tintB: Float, alpha: Float)
    external fun clearOnionFrames(host: Long)
    external fun penMoveBatch(host: Long, samples: java.nio.ByteBuffer, count: Int)
    external fun penEvent(host: Long, phase: Int, pointerId: Int, pointerType: Int, tool: Int, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float, radius: Float)
    external fun textureGeneration(host: Long): Long
    external fun layerGeneration(host: Long, layerId: Int): Long
    external fun takeStrokePatch(host: Long): ByteArray?

    /**
     * Отложенный снимок области штриха: возвращает true, пока пиксели ещё едут с GPU.
     * Вызывается рабочим потоком между кадрами — блокирующего Map в штрихе больше нет.
     */
    external fun pollStrokePatch(host: Long): Boolean
    external fun strokePatchPending(host: Long): Boolean

    /** Пиксели слоя, прочитанные во время активного штриха: критерий приёмки — ноль. */
    external fun strokeReadbacks(host: Long): Long
    /** Штрихи, оставленные на холсте без шага Undo (патч больше бюджета истории). */
    external fun historySkipped(host: Long): Long
    /**
     * Заранее снимает CPU-копию слоя («before» для Undo и пигмент смоука).
     *
     * Вызывается в спокойный момент (после открытия документа, после штриха, при смене
     * слоя): тогда нажатие пера не платит за чтение слоя с GPU.
     */
    external fun prefetchStrokeMirror(host: Long, layerId: Int): Boolean
    /** Чтения слоя целиком с GPU (промахи CPU-копии): на штрихе расти не должны. */
    external fun layerReadbacks(host: Long): Long
    /** Микросекунды подготовки «before» в последнем нажатии пера. */
    external fun strokePrepMicros(host: Long): Long
    /** Микросекунды фонового прогрева шейдеров/ресурсов (0 — прогрев не выполнялся). */
    external fun warmupMicros(host: Long): Long

    /** Смоук: сила, длина переноса, spacing и влияние давления. */
    external fun setSmudgeParams(host: Long, strength: Float, lengthPx: Float, spacingPx: Float, pressureInfluence: Float)
    external fun restoreStrokePatch(host: Long, generation: Long, x: Int, y: Int, width: Int, height: Int, pixels: ByteArray)
    external fun restoreLayerStrokePatch(host: Long, layerId: Int, generation: Long, x: Int, y: Int, width: Int, height: Int, pixels: ByteArray)
    external fun copyShaderVerified(host: Long): Boolean
    external fun replaceLayerChecked(host: Long, id: Int, width: Int, height: Int, pixels: java.nio.ByteBuffer): Int
    /**
     * Барьер штриха (Krita: `KisImageBarrierLock`): фиксирует активный штрих перед изменением
     * слоя вне штриха (замена пикселей, undo/redo патча). `true` — барьера больше нет.
     */
    external fun flushStrokeBarrier(host: Long): Boolean
    // ---- презентация в окно (DXGI flip model) ----------------------------
    // Кадр уходит прямо в swap chain окна: на двиге мыши нет Map(READ) и копии вьюпорта.
    external fun hwndOfComponent(component: java.awt.Component): Long

    /** Делает окно «сквозным» для мыши (WS_EX_TRANSPARENT/LAYERED/NOACTIVATE). */
    external fun setWindowClickThrough(hwnd: Long, enabled: Boolean)

    /**
     * Спринт 33: системное перемещение окна.
     *
     * Отдаёт жест Windows: `ReleaseCapture` + **синхронный** `WM_NCLBUTTONDOWN/HTCAPTION` — окно
     * двигает системный модальный цикл (как за настоящий заголовок), а не Compose, который на
     * каждый пиксель пересобирал иерархию и Skia-Present на EDT. Спринт 34: вызов блокирующий
     * (возвращается после отпускания кнопки), поэтому `PostMessage` больше не используется —
     * с ним жест терялся и окно не двигалось. `false` — платформа без Win32 (Linux/CI), HWND
     * не получен или окно максимизировано.
     *
     * Пока цикл идёт, приходит `WM_ENTERSIZEMOVE` (в журнале «окно: начался жест»), по
     * завершении — `WM_EXITSIZEMOVE`: фоновые обновления стартового экрана и холста на это
     * время приостанавливаются, а кадр считается один раз после жеста.
     */
    external fun beginWindowMove(hwnd: Long): Boolean
    external fun attachPresentSurface(host: Long, hwnd: Long): Boolean
    external fun detachPresentSurface(host: Long)
    external fun presentsToWindow(host: Long): Boolean
    external fun renderHostPresented(host: Long): Boolean
    external fun setCursorRing(host: Long, visible: Boolean, x: Float, y: Float, radius: Float, width: Float)

    /** Отклик кисти на нажим: кривая gamma + влияние на размер и непрозрачность. */
    external fun setPressureResponse(host: Long, gamma: Float, sizeInfluence: Float, alphaInfluence: Float)

    /** Пере-презентовать последний кадр с новым кольцом курсора (без пересчёта сцены). */
    external fun setEditOverlay(host: Long, bgra: java.nio.ByteBuffer?, width: Int, height: Int, present: Boolean)
    external fun redrawCursorRing(host: Long): Boolean

    /**
     * Перетаскивание/ресайз окна: пере-презентовать уже готовый кадр без ResizeBuffers и без
     * пересчёта сцены (DXGI растягивает back buffer на клиентскую область). Дёшево: одна Present.
     */
    external fun presentInteractiveFrame(host: Long): Boolean

    external fun installPointerAdapter(canvas: java.awt.Canvas, receiver: RendererPreview): Long
    external fun removePointerAdapter(cookie: Long)
    external fun probePointerAdapter(cookie: Long): Boolean
    external fun pointerAdapterRegistered(cookie: Long): Boolean
    external fun pointerDestroyDuringInstallForSmoke(receiver: RendererPreview): Boolean
    external fun injectContextLossForSmoke(host: Long)
    external fun closeHost(host: Long)
}
