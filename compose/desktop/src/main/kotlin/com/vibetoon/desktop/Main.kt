package com.vibetoon.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberDialogState
import androidx.compose.ui.window.rememberWindowState
import com.vibetoon.desktop.export.ExportFormat
import com.vibetoon.desktop.export.ExportResult
import com.vibetoon.desktop.export.exportCli
import com.vibetoon.desktop.export.exportTimeline
import com.vibetoon.desktop.theme.StudioPalette
import com.vibetoon.desktop.theme.StudioTheme
import com.vibetoon.domain.project.SessionStateFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess

/**
 * Сторож UI-потока: если EDT занят дольше 1.5 с, в лог уходит стек его текущей работы.
 * Без этого «приложение зависло при старте» невозможно отличить от ожидания D3D.
 */
private fun installEdtWatchdog() {
    val watchdog = Thread({
        while (true) {
            try {
                Thread.sleep(500)
            } catch (interrupted: InterruptedException) {
                return@Thread
            }
            val latch = java.util.concurrent.CountDownLatch(1)
            try {
                SwingUtilities.invokeLater { latch.countDown() }
            } catch (error: Throwable) {
                VtLog.w("startup", "EDT недоступен: ${error.message}")
                continue
            }
            if (!latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                val edt = Thread.getAllStackTraces().entries.firstOrNull {
                    it.key.name.startsWith("AWT-EventQueue")
                }?.value
                val frames = edt?.take(16)?.joinToString(" <- ") {
                    "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
                } ?: "стек недоступен"
                VtLog.w("startup", "EDT занят >1.5 c: $frames")
            }
        }
    }, "vibetoon-edt-watchdog").apply { isDaemon = true }
    watchdog.start()
}

fun main(args: Array<String>) {
    // Логи ставим до всего остального: если падает загрузка JNI/Compose, причина уже в файле.
    VtLog.install()
    // Меню/попапы/тултипы — отдельные окна (compose.layers.type=WINDOW). Иначе они рисуются
    // внутри Compose-сцены, а нативный D3D11-холст живёт в heavyweight SwingPanel и всегда
    // оказывается сверху: меню уходят под холст. Свойство читается только при старте Compose,
    // поэтому ставим его до любого Compose-кода и не перетираем явный -D из командной строки.
    if (System.getProperty("compose.layers.type") == null) {
        System.setProperty("compose.layers.type", "WINDOW")
    }
    // Skiko по умолчанию ждёт вертикальную синхронизацию внутри Present на EDT. Пока
    // Windows двигает окно, этот Present встаёт (в журнале «vibetoon-edt-watchdog:
    // Direct3DContextHandler.flush <- SkiaLayer.paint»), и окно перестаёт ходить за
    // курсором. Окно — не холст: его кадры не нужно привязывать к развёртке, а свой Present
    // (холст) живёт на vibetoon-render со своей политикой. Явный -D из командной строки
    // по-прежнему главнее.
    if (System.getProperty("skiko.vsync.enabled") == null) {
        System.setProperty("skiko.vsync.enabled", "false")
    }
    // Smoke-режимы проверяют содержимое кадра и подпись пикселей: им нужен AWT-путь,
    // а не презентация в окно, где кадр не копируется в CPU.
    if (args.any { it == "--renderer-smoke" || it == "--psd-smoke" || it == "--triangle-smoke" }) {
        System.setProperty("vibetoon.present", "false")
    }
    if (args.any { it == "--export-isolated" || it == "--export-flat-psd" ||
            it.startsWith("--export-isolated=") || it.startsWith("--export-flat-psd=") }) {
        exitProcess(exportCli(args))
    }
    val flatRequest = flatPreviewRequest(args)
    if (flatRequest != null) {
        flatPsdPreview(flatRequest.path, flatRequest.smoke)
        return
    }
    installEdtWatchdog()
    // Первое чтение jar и загрузка горячих классов — в фоне (см. StartupWarmup): на EDT это
    // давало «EDT занят >1.5 c» при первом же перетаскивании стартового окна.
    StartupWarmup.start()
    application {
        val triangleSmoke = args.contains("--triangle-smoke")
        val psdSmoke = args.contains("--psd-smoke")
        val rendererSmoke = args.contains("--renderer-smoke")
        val smoke = triangleSmoke || psdSmoke || rendererSmoke
        val triangle = triangleSmoke || args.contains("--triangle")
        val initialPsdPath = args.firstOrNull { it.startsWith("--psd=") }?.substringAfter("=")
        val layerIndex = args.firstOrNull { it.startsWith("--layer=") }?.substringAfter("=")?.toInt()
        require(!triangle || initialPsdPath == null) { "PSD preview and triangle mode are mutually exclusive" }
        require(!psdSmoke || initialPsdPath != null) { "--psd-smoke requires --psd=<path>" }
        var startup by remember { mutableStateOf<Result<Unit>?>(null) }
        LaunchedEffect(Unit) {
            startup = withContext(Dispatchers.IO) {
                val started = System.nanoTime()
                runCatching { NativeSmoke.load(); check(NativeSmoke.ping() == 2026) { "JNI ping failed" } }
                    .onSuccess {
                        VtLog.i("app", "JNI загружена, ping ok за ${(System.nanoTime() - started) / 1_000_000} ms")
                    }
                    .onFailure { VtLog.e("app", "не удалось загрузить JNI", it) }
            }
        }
        val enableStarter = !triangle && initialPsdPath == null
        val preview = remember(startup) {
            if (startup?.isSuccess == true) RendererPreview(triangle, initialPsdPath, layerIndex, enableStarterCanvas = enableStarter)
            else null
        }
        // --- Sprint 27/28: ключи, история правок и маршрутизация Undo/Redo ------------------
        //
        // Объявлено до диспетчера истории: `Ctrl+Z` должен решать, какую историю отменять, ещё
        // до того, как построен UI. Порядок объявлений здесь — часть контракта.
        // Sprint 27: данные ключей — параметры TRANSFORM и сетки MESH/WARP. Живут вместе с
        // настройками таймлайна: один sidecar, одна запись, одно восстановление.
        var editPayloads by remember { mutableStateOf(EditPayloads.EMPTY) }
        // История правок параметров (Undo/Redo для рамки и сетки, отдельно от нативных штрихов).
        val editHistory = remember { EditHistory() }
        var editHistoryVersion by remember { mutableIntStateOf(0) }
        // Sprint 28: инструмент правки и выделение на холсте.
        var editTool by remember { mutableStateOf<EditTool?>(null) }
        // Sprint 29: опорная точка трансформации (вокруг неё вращается рамка). Хранится в UI,
        // а в ключ уходит запечённый сдвиг — файл проекта остаётся прежним формата.
        var transformPivot by remember { mutableStateOf(TransformPivot.CENTER) }
        var selection by remember { mutableStateOf(Selection.NONE) }
        // Одна точка правды для Ctrl+Z / Ctrl+Y / Ctrl+Shift+Z и пунктов меню.
        val undoRouter = remember { UndoRouter() }
        val undoDecisionLog = remember { UndoDecisionLog() }
        // Доступность истории штрихов [canUndo, canRedo] в виде, доступном до объявления
        // Compose-состояния панели: маршрутизатор работает и до первого состава UI.
        val strokeHistoryFlags = remember { IntArray(2) }

        // Единый диспетчер отмены/повтора: «выполнить сейчас или как только будет можно».
        // Команды, нажатые до готовности превью (грузится JNI/окно/документ), не теряются:
        // раньше они оседали в очереди, которую после старта уже никто не разбирал, — и
        // `Ctrl+Z`/`Ctrl+Y` не работали вообще, хотя в логе было «команда отложена».
        val historyDispatch = remember { DeferredHistoryDispatch() }
        // Единый источник «текущего превью» для всех долгоживущих обработчиков.
        //
        // `DisposableEffect(awtWindow)` (потеря фокуса), `remember { PieMenuController(...) }`
        // и прочие объекты, созданные до готовности рендерера, захватывают ЗНАЧЕНИЕ `preview`
        // на момент первого состава — то есть `null`. Из-за этого пирог-меню и завершение
        // штриха при потере фокуса молча ничего не делали, а Ctrl+Z в этом окне писал
        // «превью ещё создаётся» уже при живом холсте. Теперь все читают [previewRef],
        // который обновляется на каждом составе (паттерн «current value» из Krita
        // `KisInputManager`: один актуальный указатель вместо копий в замыканиях).
        val previewRef = remember { java.util.concurrent.atomic.AtomicReference<RendererPreview?>(null) }
        SideEffect { previewRef.set(preview) }
        // Ключ разбора очереди: сколько команд ждёт. Разбор «по появлению превью» не
        // покрывал команду, отложенную позже, — теперь каждая постановка перезапускает эффект.
        var deferredCount by remember { mutableIntStateOf(0) }
        /** Выполнить отмену/повтор на конкретном превью, если оно к этому готово. */
        fun runHistoryCommand(action: ActionId): Boolean {
            val target = previewRef.get() ?: return false
            // Документ ещё грузится/идёт штрих: `undoSmart` на пустой сессии команду теряет.
            if (!target.historyReady()) return false
            val undo = action != ActionId.REDO
            val decision = undoRouter.decide(
                canUndoStroke = strokeHistoryFlags[if (undo) 0 else 1] != 0,
                canUndoParams = if (undo) editHistory.canUndo else editHistory.canRedo,
            )
            val text = undoRouter.describe(decision, undo)
            if (undoDecisionLog.shouldLog(text)) VtLog.i("history", text)
            if (decision == null) return false
            if (decision.stack == UndoStack.PARAMS) {
                // Байты, а не объекты: отмена возвращает ровно то состояние, что было.
                val bytes = (if (undo) editHistory.undo() else editHistory.redo()) ?: return false
                val restored = editHistory.restore(bytes) ?: return false
                editPayloads = restored
                // Спринт 30: откат ключа без пикселей оставлял бы деформированную картинку.
                val pixels = editHistory.pendingPixels
                if (pixels != null) {
                    target.replaceLayerPixels(pixels)
                    // Спринт 33: вместе с буфером слоя возвращается то, что ушло за его рамку.
                    target.setOverscan(editHistory.pendingOverscan)
                    VtLog.i(
                        "deform",
                        "откат пикселей слоя ${pixels.layerId} (${if (undo) "Undo" else "Redo"}), " +
                            "за рамкой=${editHistory.pendingOverscan?.let { "${it.width}×${it.height}" } ?: "нет"}",
                    )
                }
                editHistoryVersion += 1
                return true
            }
            target.undoSmart(!undo)
            return true
        }
        LaunchedEffect(preview, deferredCount) {
            val ready = preview ?: return@LaunchedEffect
            if (historyDispatch.isEmpty) return@LaunchedEffect
            // Ждём готовности истории (документ открывается секундами), но не бесконечно.
            var waitedMs = 0
            while (!ready.historyReady() && waitedMs < DEFERRED_HISTORY_TIMEOUT_MS) {
                delay(50)
                waitedMs += 50
            }
            val applied = historyDispatch.drain(::runHistoryCommand)
            deferredCount = historyDispatch.pending
            if (applied > 0) {
                VtLog.i("keys", "отложенных команд выполнено: $applied (ждали $waitedMs мс)")
            } else if (!historyDispatch.isEmpty) {
                VtLog.w("keys", "отложенные команды не выполнены: история не готова за ${DEFERRED_HISTORY_TIMEOUT_MS} мс " +
                    "(в очереди ${historyDispatch.pending})")
            }
        }
        // Studio default is 1280x820; clamp it to the desktop work area so small or virtual
        // screens (CI runners run at 1024x768) still show the whole frameless window.
        val workArea = remember {
            runCatching {
                java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            }.getOrNull()
        }
        // Windows keeps a few invisible resize pixels around a frameless frame, so leave a margin
        // instead of filling the work area exactly.
        val maxWindowWidth = ((workArea?.width?.takeIf { it > 0 } ?: 1328) - 48).coerceAtLeast(960)
        val maxWindowHeight = ((workArea?.height?.takeIf { it > 0 } ?: 868) - 48).coerceAtLeast(640)
        val state = rememberWindowState(
            width = minOf(1280, maxWindowWidth).dp,
            height = minOf(820, maxWindowHeight).dp,
        )
        var timelinePlaying by remember { mutableStateOf(false) }
        fun setTimelinePlayback(active: Boolean) {
            timelinePlaying = active
            val apply: () -> Unit = { previewRef.get()?.setTimelinePlaybackActive(active); Unit }
            if (SwingUtilities.isEventDispatchThread()) apply() else SwingUtilities.invokeLater(apply)
        }
        var exportFps by remember { mutableIntStateOf(10) }
        // Sprint 24: диалог экспорта с диапазоном кадров. null — весь ролик.
        var exportRange by remember { mutableStateOf<com.vibetoon.desktop.export.ExportFrameRange?>(null) }
        // Размер холста для журнала: обновляется с той же частотой, что и панель слоёв, и не
        // дёргает readLayer — это значение уже посчитано превью.
        val canvasGeometry: Pair<Int, Int>? = preview?.canvasSize()
        var exportFormat by remember { mutableStateOf(ExportFormat.GIF) }
        var showExportDialog by remember { mutableStateOf(false) }
        // Sprint 26: режим таймлайна (покадровая/ключевые кадры), заполнение промежутков,
        // профиль кривой и ключи. Живут рядом с остальным состоянием таймлайна и пишутся
        // sidecar-файлом `<проект>.timeline`, поэтому формат `.vtproj` не меняется.
        var timelineSettings by remember { mutableStateOf(TimelineSettings()) }
        // Спринт 31: эффекты слоя и символы. Живут рядом с ключами и сохраняются в тот же
        // sidecar (версия 3); старые файлы читаются с пустыми списками.
        var fxStack by remember { mutableStateOf(listOf<FxLayerSpec>()) }
        SideEffect { preview?.setFxStack(fxStack) }
        var symbols by remember { mutableStateOf(listOf<SymbolSpec>()) }
        SideEffect { preview?.setSymbols(symbols) }
        var selectedSymbolId by remember { mutableStateOf<Int?>(null) }
        // Автосейв: включается только после первого реального сохранения проекта (см. AutosavePolicy).
        var autosaveLastAtMs by remember { mutableStateOf(0L) }
        var autosaveWrites by remember { mutableIntStateOf(0) }
        var recoveryCandidate by remember { mutableStateOf<java.nio.file.Path?>(null) }
        // Playback options are declared before the playback effect that reads them.
        var loopPlayback by remember { mutableStateOf(true) }
        var loopIn by remember { mutableIntStateOf(0) }
        var loopOut by remember { mutableIntStateOf(EditableSessionModel.MAX_FRAMES - 1) }
        var measuredPlaybackFps by remember { mutableFloatStateOf(0f) }

        // Sprint 28: сцена правки и коммит жеста.
        //
        // Провайдер читает текущее состояние через делегаты Compose, поэтому после каждой правки
        // он видит свежие ключи без пересоздания эффекта; коммит идёт единственным путём —
        // `EditPipeline` → ключи `TRANSFORM`/`MESH`/`WARP` → `EditHistory` (байты).
        DisposableEffect(preview) {
            val target = preview
            if (target != null) {
                target.editSceneProvider = {
                    val frame = target.latestTimelineSnapshot?.activeIndex ?: 0
                    val size = target.canvasSize()
                    val kind = if (editTool?.keyKind == KeyKind.WARP) KeyKind.WARP else KeyKind.MESH
                    // Спринт 34: пока деформер не анимирован (ключей `MESH`/`WARP` нет вовсе),
                    // показывается авто-сетка по альфе слоя — порт мобильного VibeToon
                    // ([DeformAutoGrid]). Как только ключи есть, работает прежняя интерполяция
                    // `EditPipeline.gridFor`: выдумывать сетку на промежуточном кадре нельзя.
                    val keyedGrid = EditPipeline.gridFor(timelineSettings, editPayloads, frame, kind)
                    val gridForScene = if (DeformAutoKeyPolicy.animated(timelineSettings, editPayloads, kind)) {
                        keyedGrid
                    } else {
                        target.autoGridFor(kind) ?: keyedGrid
                    }
                    EditScene(
                        selection = selection,
                        transform = EditPipeline.transformFor(timelineSettings, editPayloads, frame),
                        grid = gridForScene,
                        gridKind = kind,
                        settings = timelineSettings,
                        payloads = editPayloads,
                        frame = frame,
                        canvasWidth = (size?.first ?: EditableSessionModel.STARTER_WIDTH).toFloat(),
                        canvasHeight = (size?.second ?: EditableSessionModel.STARTER_HEIGHT).toFloat(),
                        // Sprint 29: опорная точка и радиус влияния Warp — часть сцены правки,
                        // поэтому жест и оверлей читают их из одного места.
                        pivot = selection.bounds?.let { TransformPivotPolicy.pivotOf(transformPivot, it) },
                        warpRadiusPx = if (editTool == EditTool.WARP) {
                            WarpInfluence.defaultRadiusPx(
                                (size?.first ?: EditableSessionModel.STARTER_WIDTH).toFloat(),
                                (size?.second ?: EditableSessionModel.STARTER_HEIGHT).toFloat(),
                            )
                        } else {
                            0f
                        },
                    )
                }
                target.onEditCommit = { step ->
                    // Sprint 29, блок 1/2: авто-ключи деформации по правилам мобильного VibeToon
                    // (`DeformAutoKeyPolicy`, порт `domain/anim/DeformAutoKey.kt`). Политика
                    // применяется после конвейера и перед историей, поэтому в `Undo` уходят
                    // ровно те ключи, которые видит пользователь (включая ключ кадра 0).
                    var settingsAfter = step.settings
                    var payloadsAfter = step.payloads
                    val deformKind = editTool?.keyKind?.takeIf { it == KeyKind.MESH || it == KeyKind.WARP }
                    if (deformKind != null) {
                        val grid = payloadsAfter.gridAt(deformKind, step.frame)
                        if (grid != null) {
                            val auto = DeformAutoKeyPolicy.key(settingsAfter, payloadsAfter, deformKind, step.frame, grid)
                            if (auto.changed) {
                                settingsAfter = auto.settings
                                payloadsAfter = auto.payloads
                                VtLog.i(
                                    "edit",
                                    "авто-ключи $deformKind @ ${step.frame}: кадры ${auto.addedFrames}, " +
                                        "кадр 0=${auto.baselineAtZero}, сетка выровнена=${auto.dimensionsAdjusted}",
                                )
                            }
                        }
                    }
                    val changed = editHistory.push(
                        step.label,
                        editPayloads,
                        payloadsAfter,
                    )
                    if (changed) {
                        undoRouter.noteParamCommit()
                        editHistoryVersion += 1
                    }
                    timelineSettings = settingsAfter
                    editPayloads = payloadsAfter
                    selection = step.selection
                    VtLog.i(
                        "edit",
                        "${step.label}: ключей ${step.settings.sortedKeys.size}, " +
                            if (changed) "в историю" else "без изменений",
                    )
                }
                // Спринт 30: пиксели слоя запеклись — снимок «до/после» в ту же запись истории,
                // чтобы Ctrl+Z возвращал ключ и картинку вместе.
                target.onEditPixels = { baked ->
                    // Спринт 33: пиксели за рамкой слоя — часть правки, отменяются вместе с ней.
                    val attached = editHistory.attachPixels(
                        before = baked.before,
                        after = baked.after,
                        overscanBefore = baked.overscanBefore,
                        overscanAfter = baked.overscanAfter,
                    )
                    if (attached) editHistoryVersion += 1
                    VtLog.i(
                        "deform",
                        "пиксели слоя ${baked.before.layerId} в истории: " +
                            "${baked.before.width}×${baked.before.height}, запись=${if (attached) "есть" else "не найдена"}",
                    )
                }
                target.onSelectionChanged = { updated ->
                    selection = updated
                    VtLog.i("edit", "выделение: ${updated.shape.name}, точек ${updated.points.size}")
                }
                // Sprint 29-fix: превью сбрасывает режим правки при смене документа (новый проект,
                // открытие проекта/PSD). UI обязан выключить инструмент и убрать рамку старого
                // документа, иначе новый стартует «внутри» чужого кадра.
                target.onEditToolReset = {
                    editTool = null
                    selection = Selection.NONE
                    undoRouter.noteEditMode(false)
                    VtLog.i("edit", "инструмент правки сброшен сменой документа")
                }
            }
            onDispose {
                target?.editSceneProvider = null
                target?.onEditCommit = null
                target?.onSelectionChanged = null
                target?.onEditToolReset = null
                target?.onEditPixels = null
            }
        }
        LaunchedEffect(preview, selection, transformPivot, editHistoryVersion) {
            preview?.requestEditOverlay()
        }
        LaunchedEffect(preview, editTool) {
            preview?.setEditTool(editTool)
            undoRouter.noteEditMode(editTool != null)
            if (editTool != null && !selection.isActive) {
                // Без выделения тянуть нечего: даём рамке стартовую область, ручки видны сразу.
                val size = preview?.canvasSize()
                val w = (size?.first ?: EditableSessionModel.STARTER_WIDTH).toFloat()
                val h = (size?.second ?: EditableSessionModel.STARTER_HEIGHT).toFloat()
                val inset = 0.1f
                selection = Selection(
                    SelectionShape.RECTANGLE,
                    listOf(ImagePoint(w * inset, h * inset), ImagePoint(w * (1f - inset), h * (1f - inset))),
                )
            }
        }

        if (smoke) {
            LaunchedEffect(preview, startup) {
                val startupResult = startup ?: return@LaunchedEffect
                try {
                    check(preview != null) { "Native startup: ${startupResult.exceptionOrNull()}" }
                    // Ожидание первых кадров — с запасом по времени, а не фиксированные 4 с.
                    // Причина (sprint 27): на загруженном раннере с WARP программный рендерер
                    // и раскладка текста стартового экрана вместе легко уходят за 4 секунды
                    // («Preview did not start» при полностью рабочем приложении). Утверждение
                    // прежнее — ждём столько, сколько нужно, но не больше 25 с.
                    val requiredFrames = if (triangle) 2 else 1
                    var startupWaited = 0
                    while (startupWaited < 250 && preview.framesCompleted < requiredFrames && preview.lastError == null) {
                        delay(100)
                        startupWaited += 1
                        if (startupWaited % 50 == 0) {
                            // Диагностика смоука: видно, живёт ли насос кадров и что мешает.
                            val edtStack = Thread.getAllStackTraces().entries
                                .firstOrNull { it.key.name.contains("AWT-EventQueue") }
                                ?.value?.take(10)?.joinToString(" <- ") { it.toString().substringAfter("(").take(48) }
                            VtLog.i(
                                "smoke",
                                "ждём кадры ${startupWaited / 10} c: frames=${preview.framesCompleted} " +
                                    "error=${preview.lastError} canvas=${preview.canvasSize()} " +
                                    "pointer=${preview.pointerInstalled} redraws=${preview.fullRedraws} " +
                                    "size=${preview.size} showing=${preview.isShowing} " +
                                    "threads=${Thread.getAllStackTraces().keys.joinToString(",") { it.name }} " +
                                    "edt=[$edtStack]",
                            )
                        }
                    }
                    if (!(preview.lastError == null && preview.framesCompleted >= requiredFrames)) {
                        // Причина «0 кадров» бывает не в рендерере: если холст не получил размер,
                        // ни один кадр не закажется. Печатаем цепочку компонентов и стеки.
                        val ancestry = generateSequence(preview as java.awt.Component) { it.parent }
                            .take(8)
                            .joinToString(" <- ") {
                                "${it.javaClass.simpleName}:${it.size.width}x${it.size.height}:vis=${it.isVisible}"
                            }
                        VtLog.w("smoke", "холст: instance=${System.identityHashCode(preview)} ancestry=[$ancestry]")
                        for ((thread, stack) in Thread.getAllStackTraces()) {
                            if (!thread.name.contains("AWT-EventQueue") && !thread.name.contains("render")) continue
                            VtLog.w("smoke", "поток ${thread.name}: " + stack.take(18).joinToString(" <- ") { it.toString().substringAfter("com.vibetoon").take(80) })
                        }
                    }
                    check(preview.lastError == null && preview.framesCompleted >= requiredFrames) {
                        "Preview did not start: ${preview.lastError} (кадров ${preview.framesCompleted} из $requiredFrames за ${startupWaited * 100} мс)"
                    }
                    if (!triangle) {
                        // «Праздный рендерер не рисует» — но проверять это надо после того, как
                        // насос успокоится: сразу после первого кадра ещё идут отложенные
                        // пере-презентации (ResizeSmoothing, повторная привязка окна), и старая
                        // проверка «за эту конкретную секунду кадров не прибавилось» ловила их,
                        // а не настоящий цикл. Ждём окно тишины 1.2 с, но не дольше 20 с.
                        var quiet = 0
                        var lastFrames = preview.framesCompleted
                        var idleWaited = 0
                        while (quiet < 12 && idleWaited < 200) {
                            delay(100)
                            idleWaited += 1
                            val nowFrames = preview.framesCompleted
                            if (nowFrames == lastFrames) {
                                quiet += 1
                            } else {
                                quiet = 0
                                lastFrames = nowFrames
                            }
                        }
                        check(quiet >= 12) {
                            "Idle renderer kept rendering (кадров ${preview.framesCompleted}, " +
                                "тишины ${quiet * 100} мс за ${idleWaited * 100} мс)"
                        }
                    }
                    if (rendererSmoke) {
                        // Verify starter canvas interactive drawing (no --psd required!) + Brush/Eraser/Marker + per-layer retention + PNG/ZIP/GIF/MOV export
                        var attempts = 0
                        while ((!preview.pointerInstalled || preview.latestLayerPanel.layers.size < 2) && attempts++ < 100) delay(100)
                        check(preview.pointerInstalled && preview.latestLayerPanel.layers.size == 2 && preview.latestLayerPanel.selectedIndex == 0) {
                            "Starter canvas did not initialize two interactive layers: ${preview.latestLayerPanel}"
                        }
                        val blankSig = preview.frameSignature
                        val center = checkNotNull(preview.activeLayerScreenCenter()) { "Starter canvas active layer center missing" }
                        SwingUtilities.invokeLater {
                            preview.setTool(StrokeTool.BRUSH)
                            preview.syntheticMouse(center.first - 15, center.second, center.first + 15, center.second)
                        }
                        attempts = 0
                        while ((preview.frameSignature == blankSig || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(!preview.strokePending() && preview.frameSignature != blankSig) { "Starter canvas mouse drag did not draw" }
                        val afterLayer1Sig = preview.frameSignature
                        // Спринт 20, п.2: прогрев шейдеров/состояний выполнен до первого штриха.
                        check(preview.gpuWarmupMicros > 0L) { "Фоновый прогрев GPU не выполнился" }
                        // Спринт 20, п.3: нажатие пера не читает слой с GPU и не готовит «before»
                        // синхронно — копия уже снята заранее (prefetchStrokeMirror).
                        check(preview.layerReadbackCount == 0L) {
                            "Штрих читал слой с GPU: readbacks=${preview.layerReadbackCount}"
                        }
                        check(preview.lastStrokePrepMicros < 8_000L) {
                            "Подготовка штриха заняла ${preview.lastStrokePrepMicros} us (ждём < 8000)"
                        }
                        // Отмена/повтор через тот же путь, что и хоткеи (`undoSmart`): команда,
                        // поданная при готовом документе, выполняется сразу, а не встаёт в
                        // очередь — в логе раунда 23 она оставалась «отложенной» навсегда.
                        check(preview.historyReady()) { "historyReady() ложно при готовом документе" }
                        SwingUtilities.invokeLater { preview.undoSmart(false) }
                        attempts = 0
                        while (preview.frameSignature != blankSig && attempts++ < 100) delay(100)
                        check(preview.frameSignature == blankSig) { "undoSmart не отменил штрих (${preview.latestLayerPanel.error})" }
                        SwingUtilities.invokeLater { preview.undoSmart(true) }
                        attempts = 0
                        while (preview.frameSignature != afterLayer1Sig && attempts++ < 100) delay(100)
                        check(preview.frameSignature == afterLayer1Sig) { "undoSmart(true) не вернул штрих (${preview.latestLayerPanel.error})" }
                        // Switch to Layer 2 and verify Layer 1 stroke remains visible!
                        val beforeSwitch = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(1) }
                        attempts = 0
                        while ((preview.latestLayerPanel.selectedIndex != 1 || preview.latestLayerPanel.selecting || preview.framesCompleted <= beforeSwitch) && attempts++ < 100) delay(100)
                        check(preview.frameSignature == afterLayer1Sig) { "Switching to Layer 2 lost Layer 1 stroke" }
                        SwingUtilities.invokeLater {
                            preview.setTool(StrokeTool.MARKER)
                            preview.syntheticMouse(center.first, center.second - 15, center.first, center.second + 15)
                        }
                        attempts = 0
                        while ((preview.frameSignature == afterLayer1Sig || preview.strokePending()) && attempts++ < 100) delay(100)
                        val afterBothLayersSig = preview.frameSignature
                        check(afterBothLayersSig != afterLayer1Sig) { "Layer 2 marker stroke did not render" }
                        // Hide Layer 1 -> signature changes, still differs from blank because Layer 2 is visible
                        val beforeHide = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.toggleLayerVisibility(0) }
                        attempts = 0
                        while (preview.framesCompleted <= beforeHide && attempts++ < 100) delay(100)
                        check(preview.frameSignature != afterBothLayersSig && preview.frameSignature != blankSig) {
                            "Hiding Layer 1 did not isolate Layer 2 stroke"
                        }
                        // Unhide Layer 1 -> restores combined signature
                        val beforeUnhide = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.toggleLayerVisibility(0) }
                        attempts = 0
                        while (preview.framesCompleted <= beforeUnhide && attempts++ < 100) delay(100)
                        check(preview.frameSignature == afterBothLayersSig) { "Restoring Layer 1 visibility did not restore composite" }
                        // Спринт 20, п.4: калька не должна превращать локальный мазок в полный кадр.
                        // Экран включается тем же путём, что и меню, затем ждём, пока кадры
                        // успокоятся (первая загрузка кадров кальки — законная полная перерисовка),
                        // и только после этого меряем следующий мазок.
                        SwingUtilities.invokeLater {
                            preview.setOnionSettings(OnionSkinSettings(enabled = true, before = 2, after = 2))
                        }
                        // Ждём, пока калька появится в строке кадра (в документе с одним кадром
                        // соседей нет — тогда проверяется только «нет полных перерисовок»).
                        attempts = 0
                        while (preview.onionLayerCount == 0 && attempts++ < 30) delay(100)
                        val onionWarm = preview.framesCompleted
                        attempts = 0
                        while (preview.framesCompleted <= onionWarm && attempts++ < 30) delay(100)
                        val fullBeforeOnionDab = preview.fullRedraws
                        val partialBeforeOnionDab = preview.partialRedraws
                        val prepFrameBefore = preview.framesCompleted
                        SwingUtilities.invokeLater {
                            preview.setTool(StrokeTool.BRUSH)
                            preview.syntheticMouse(center.first - 10, center.second + 10, center.first + 10, center.second + 10)
                        }
                        attempts = 0
                        while ((preview.strokePending() || preview.framesCompleted <= prepFrameBefore) && attempts++ < 100) delay(100)
                        check(preview.fullRedraws - fullBeforeOnionDab <= 1L) {
                            "Калька вызвала полную перерисовку холста: полных=${preview.fullRedraws} " +
                                "(было $fullBeforeOnionDab), калька-полных=${preview.onionFullRepaints}"
                        }
                        // Мазок обязан перерисовать прямоугольник, а не холст целиком.
                        check(preview.partialRedraws > partialBeforeOnionDab) {
                            "Мазок с калькой не перерисовал область: по области=${preview.partialRedraws} " +
                                "(было $partialBeforeOnionDab)"
                        }
                        if (preview.onionLayerCount > 0) {
                            println("Calque: калька=${preview.onionLayerCount} слотов, " +
                                "калька-вывод=${preview.onionOverlayFrames}, " +
                                    "калька-обновл=${preview.onionOverlayUpdates}, " +
                                    "калька-полных=${preview.onionFullRepaints}")
                        } else {
                            println("Calque: в стартовом документе нет соседних кадров — проверен только путь 'без полных перерисовок'")
                        }
                        // Калька снова выключена и кадр успокоился: дальше смоук сравнивает
                        // подписи кадров, а включённая калька рисует соседние кадры поверх.
                        val onionOffFrame = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.setOnionSettings(OnionSkinSettings(enabled = false)) }
                        attempts = 0
                        while (preview.framesCompleted <= onionOffFrame && attempts++ < 50) delay(100)
                        // Add blank frame, draw on Frame 2, and export PNG/ZIP/GIF/MOV with strokes
                        val beforeBlankAdd = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.applyTimelineAction(RendererPreview.WorkingTimelineAction.ADD_BLANK) }
                        attempts = 0
                        while ((preview.latestTimelineSnapshot?.frameCount != 2 || preview.framesCompleted <= beforeBlankAdd) && attempts++ < 100) delay(100)
                        check(preview.frameSignature == blankSig) { "Added blank frame was not blank" }
                        SwingUtilities.invokeLater {
                            preview.setTool(StrokeTool.BRUSH)
                            preview.syntheticMouse(center.first, center.second)
                        }
                        attempts = 0
                        while ((preview.frameSignature == blankSig || preview.strokePending()) && attempts++ < 100) delay(100)
                        val exportDir = withContext(Dispatchers.IO) { Files.createTempDirectory("vibetoon starter export smoke ") }
                        try {
                            for (format in listOf(ExportFormat.PNG, ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)) {
                                val out = exportDir.resolve("starter.${format.name.lowercase()}")
                                var done: ExportResult? = null
                                SwingUtilities.invokeLater {
                                    check(preview.exportWorkingSession(format, 10, out) { done = it }) { "Export lock rejected $format" }
                                }
                                attempts = 0
                                while (done == null && attempts++ < 200) delay(100)
                                check(done is ExportResult.Success && Files.size(out) > 0) { "Starter session export $format failed: $done" }
                            }
                            withContext(Dispatchers.IO) {
                                ZipFile(exportDir.resolve("starter.zip").toFile()).use { zip ->
                                    val entries = zip.entries().asSequence().toList()
                                    check(entries.size == 2) { "Expected 2 timeline frames in starter ZIP" }
                                    check(entries.all { ImageIO.read(zip.getInputStream(it)) != null })
                                }
                            }
                        } finally {
                            withContext(Dispatchers.IO) {
                                Files.walk(exportDir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                            }
                        }
                        println("Starter canvas interactive drawing, multi-layer visibility/retention, 2-frame timeline and PNG/ZIP/GIF/MOV export smoke OK")
                    }
                    if (psdSmoke) {
                        val psdPath = checkNotNull(initialPsdPath)
                        val initial = preview.latestLayerPanel
                        val target = initial.layers.indices.firstOrNull { it != initial.selectedIndex && isPreviewable(initial.layers[it]) }
                            ?: error("PSD smoke needs a second previewable layer")
                        val beforeSelection = preview.framesCompleted
                        SwingUtilities.invokeLater {
                            preview.selectLayer(target)
                            // Same-EDT burst while selecting: repeats and a different request must not queue.
                            preview.selectLayer(target)
                            initial.selectedIndex?.let { preview.selectLayer(it) }
                        }
                        var attempts = 0
                        while ((preview.latestLayerPanel.selectedIndex != target || preview.framesCompleted <= beforeSelection) && attempts++ < 100) delay(100)
                        check(preview.latestLayerPanel.selectedIndex == target && preview.framesCompleted > beforeSelection && preview.latestLayerPanel.error == null) {
                            "Layer selection failed: ${preview.latestLayerPanel}"
                        }
                        // During asynchronous metadata/export work the canvas and selection must not mutate.
                        check(SwingUtilities.isEventDispatchThread())
                        val lockedSignature = preview.frameSignature
                        val lockedCenter = checkNotNull(preview.activeLayerScreenCenter())
                        check(preview.lockOperations())
                        try {
                            preview.syntheticMouse(lockedCenter.first, lockedCenter.second)
                            check(!preview.strokePending() && preview.frameSignature == lockedSignature)
                            check(!preview.selectLayer(checkNotNull(initial.selectedIndex)))
                            // Enqueued callbacks deliberately run after unlock; epoch must reject them.
                            preview.onNativePointer(0, 904, 0, 0, .5f, .5f, 1f, 0f, 0f)
                            preview.onNativePointer(2, 904, 0, 0, .5f, .5f, 1f, 0f, 0f)
                        } finally { preview.unlockOperations() }
                        withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                        check(!preview.strokePending() && preview.frameSignature == lockedSignature)
                        println("Synthetic operation lock blocks input, delayed pointer and selection")
                        // Exercise the isolated timeline coordinator against asynchronous selection/upload,
                        // then decode and encode its two original exposures to a real ZIP.
                        val timelineSmoke = EditorTimelineController()
                        timelineSmoke.sync(psdPath, preview.latestLayerPanel)
                        check(timelineSmoke.apply(EditorTimelineController.Action.ADD, preview.latestLayerPanel) { preview.selectLayer(it) })
                        val originalIndex = checkNotNull(initial.selectedIndex)
                        val beforeTimelineSelection = preview.framesCompleted
                        check(preview.selectLayer(originalIndex))
                        attempts = 0
                        while ((preview.latestLayerPanel.selecting || preview.latestLayerPanel.selectedIndex != originalIndex ||
                                    preview.framesCompleted <= beforeTimelineSelection) && attempts++ < 100) delay(100)
                        check(preview.latestLayerPanel.selectedIndex == originalIndex && preview.latestLayerPanel.error == null) {
                            "Timeline source selection failed"
                        }
                        timelineSmoke.sync(psdPath, preview.latestLayerPanel)
                        val beforeTimelinePrevious = preview.framesCompleted
                        check(timelineSmoke.apply(EditorTimelineController.Action.PREVIOUS, preview.latestLayerPanel) { preview.selectLayer(it) })
                        attempts = 0
                        while ((preview.latestLayerPanel.selecting || preview.latestLayerPanel.selectedIndex != target ||
                                    preview.framesCompleted <= beforeTimelinePrevious) && attempts++ < 100) delay(100)
                        check(preview.latestLayerPanel.selectedIndex == target && preview.latestLayerPanel.error == null) {
                            "Timeline previous selection did not restore target"
                        }
                        timelineSmoke.sync(psdPath, preview.latestLayerPanel)
                        check(!timelineSmoke.busy && timelineSmoke.snapshot()?.position == 0)
                        val smokeState = checkNotNull(timelineSmoke.snapshot())
                        val smokeRecords = preview.latestLayerPanel.layers.toList()
                        withContext(Dispatchers.IO) {
                            val dir = Files.createTempDirectory("vibetoon timeline smoke ")
                            val out = dir.resolve("frames.zip")
                            try {
                                val result = exportTimeline(Path.of(psdPath), smokeRecords, smokeState, ExportFormat.ZIP, out)
                                check(result is ExportResult.Success && result.frameCount == 2) { "Timeline ZIP failed: $result" }
                                ZipFile(out.toFile()).use { zip ->
                                    val entries = zip.entries().asSequence().toList()
                                    check(entries.size == 2)
                                    check(entries.all { ImageIO.read(zip.getInputStream(it)) != null })
                                }
                            } finally { Files.deleteIfExists(out); Files.deleteIfExists(dir) }
                        }
                        println("Synthetic timeline controller, async PSD selection, drawFrame and ZIP decode smoke OK")
                        SwingUtilities.invokeLater { preview.selectLayer(-1) }
                        attempts = 0
                        while (preview.latestLayerPanel.error == null && attempts++ < 100) delay(100)
                        check(preview.latestLayerPanel.selectedIndex == target && preview.latestLayerPanel.error != null) { "Invalid selection changed state" }
                        // The composited PSD fixture fits a 4800x7000 canvas with 16x12 layers; zoom onto the
                        // selected layer, otherwise its screen footprint is sub-pixel and synthetic input misses it.
                        val beforeFocusFrames = preview.framesCompleted
                        SwingUtilities.invokeLater { check(preview.focusActiveLayerForSmoke(40f)) { "Could not focus the active PSD layer" } }
                        attempts = 0
                        while (preview.framesCompleted <= beforeFocusFrames && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeFocusFrames) { "Preview did not redraw after focusing the layer" }
                        val signature = preview.frameSignature
                        check(preview.pointerInstalled) { "HWND pointer adapter did not install" }
                        val statusBefore = preview.pointerStatusCount
                        check(preview.probePointer()) { "Could not post pointer probe" }
                        attempts = 0
                        while (preview.pointerStatusCount <= statusBefore && attempts++ < 100) delay(100)
                        check(preview.pointerStatusCount > statusBefore) { "HWND subclass probe not acknowledged" }
                        val targetCenter = checkNotNull(preview.activeLayerScreenCenter()) { "Active PSD layer center unavailable" }
                        SwingUtilities.invokeLater { preview.syntheticMouse(targetCenter.first, targetCenter.second) }
                        attempts = 0
                        while (preview.frameSignature == signature && attempts++ < 100) delay(100)
                        check(preview.frameSignature != signature) { "Synthetic mouse stroke did not update frame: ${preview.latestLayerPanel.error}" }
                        attempts = 0
                        while (preview.strokePending() && attempts++ < 100) delay(100)
                        check(!preview.strokePending()) { "Synthetic mouse stroke did not finish" }
                        val beforeSettleFrames = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.invalidateFrame() }
                        attempts = 0
                        while (preview.framesCompleted <= beforeSettleFrames && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeSettleFrames) { "Preview did not redraw after mouse stroke" }
                        val afterMouse = preview.frameSignature
                        val beforeUndoFrames = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.moveStrokeHistory(false) }
                        attempts = 0
                        while ((preview.framesCompleted <= beforeUndoFrames || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeUndoFrames && preview.frameSignature == signature) {
                            "Stroke undo did not restore drawFrame pixels: before=$signature afterStroke=$afterMouse afterUndo=${preview.frameSignature}, error=${preview.latestLayerPanel.error}"
                        }
                        val beforeRedoFrames = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.moveStrokeHistory(true) }
                        attempts = 0
                        while ((preview.framesCompleted <= beforeRedoFrames || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeRedoFrames && preview.frameSignature == afterMouse) { "Stroke redo did not restore drawFrame pixels" }
                        println("Synthetic mouse stroke history undo/redo drawFrame pixels OK")
                        // Verify switching PSD layers and coming back preserves strokes!
                        val beforeLayerBounce = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(originalIndex) }
                        attempts = 0
                        while ((preview.latestLayerPanel.selectedIndex != originalIndex || preview.latestLayerPanel.selecting || preview.framesCompleted <= beforeLayerBounce) && attempts++ < 100) delay(100)
                        val beforeLayerReturn = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(target) }
                        attempts = 0
                        while ((preview.latestLayerPanel.selectedIndex != target || preview.latestLayerPanel.selecting || preview.framesCompleted <= beforeLayerReturn) && attempts++ < 100) delay(100)
                        check(preview.frameSignature == afterMouse) { "Switching PSD layers discarded committed stroke!" }
                        val beforeReselectFrames = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(target); preview.invalidateFrame() }
                        attempts = 0
                        while (preview.framesCompleted <= beforeReselectFrames && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeReselectFrames && preview.frameSignature == afterMouse &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.selecting) {
                            "Re-selecting current layer changed the preview"
                        }
                        val requestedInvalid = java.util.concurrent.atomic.AtomicBoolean(false)
                        SwingUtilities.invokeLater { preview.selectLayer(-1); requestedInvalid.set(true) }
                        attempts = 0
                        while ((!requestedInvalid.get() || preview.latestLayerPanel.selecting || preview.latestLayerPanel.error == null) && attempts++ < 100) delay(100)
                        check(requestedInvalid.get() && !preview.latestLayerPanel.selecting && preview.latestLayerPanel.error != null &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                            "Invalid selection did not retain the previously committed selection"
                        }
                        val beforeInvalidRedraw = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.invalidateFrame() }
                        attempts = 0
                        while (preview.framesCompleted <= beforeInvalidRedraw && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeInvalidRedraw && preview.frameSignature == afterMouse) {
                            "Invalid selection changed the preview after redraw"
                        }
                        val undoAfterInvalid = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.moveStrokeHistory(false) }
                        attempts = 0
                        while ((preview.framesCompleted <= undoAfterInvalid || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > undoAfterInvalid && preview.frameSignature == signature) {
                            "Pre-upload selection failure lost stroke undo"
                        }
                        val redoAfterInvalid = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.moveStrokeHistory(true) }
                        attempts = 0
                        while ((preview.framesCompleted <= redoAfterInvalid || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > redoAfterInvalid && preview.frameSignature == afterMouse) {
                            "Pre-upload selection failure lost stroke redo"
                        }
                        println("Synthetic invalid selection preserves stroke undo/redo drawFrame OK")
                        val normX = (targetCenter.first + 0.5f) / preview.width.coerceAtLeast(1)
                        val normY = (targetCenter.second + 0.5f) / preview.height.coerceAtLeast(1)
                        preview.onNativePointer(0, 17, 0, 1, normX, normY, 1f, 20f, -20f)
                        preview.onNativePointer(2, 17, 0, 1, normX, normY, 1f, 20f, -20f)
                        attempts = 0
                        while (preview.frameSignature == afterMouse && attempts++ < 100) delay(100)
                        check(preview.frameSignature != afterMouse) { "Synthetic native pen route failed: ${preview.latestLayerPanel.error}" }
                        attempts = 0
                        while (preview.strokePending() && attempts++ < 100) delay(100)
                        check(!preview.strokePending()) { "Synthetic pen stroke did not finish" }
                        val beforeInvalidPen = preview.frameSignature
                        preview.onNativePointer(0, 18, 0, 0, normX, normY, Float.NaN, 0f, 0f)
                        preview.onNativePointer(2, 18, 0, 0, normX, normY, 1f, 0f, 0f)
                        withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                        check(!preview.strokePending() && preview.frameSignature == beforeInvalidPen &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                            "Malformed synthetic pointer changed preview or left a pending stroke"
                        }
                        val beforeCancelled = preview.frameSignature
                        preview.onNativePointer(0, 19, 0, 0, normX, normY, 1f, 0f, 0f)
                        preview.onNativePointer(1, 19, 0, 0, normX, normY, Float.NaN, 0f, 0f)
                        withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                        attempts = 0
                        while (preview.strokePending() && attempts++ < 100) delay(100)
                        check(!preview.strokePending()) { "Malformed active pointer was not cancelled" }
                        val beforeCancelRedraw = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.invalidateFrame() }
                        attempts = 0
                        while (preview.framesCompleted <= beforeCancelRedraw && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeCancelRedraw && preview.frameSignature == beforeCancelled &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                            "Malformed active pointer cancellation changed preview or selection"
                        }
                        val beforeBadEraser = preview.frameSignature
                        preview.onNativePointer(0, 20, 0, 0, normX, normY, 1f, 0f, 0f)
                        preview.onNativePointer(1, 20, 0, 2, normX, normY, 1f, 0f, 0f)
                        withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                        attempts = 0
                        while (preview.strokePending() && attempts++ < 100) delay(100)
                        check(!preview.strokePending()) { "Malformed eraser flag left a pending stroke" }
                        val beforeEraserRedraw = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.invalidateFrame() }
                        attempts = 0
                        while (preview.framesCompleted <= beforeEraserRedraw && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeEraserRedraw && preview.frameSignature == beforeBadEraser &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                            "Malformed eraser flag cancellation changed preview or selection"
                        }
                        val beforeAdapterLoss = preview.frameSignature
                        preview.onNativePointer(0, 21, 0, 0, normX, normY, 1f, 0f, 0f)
                        preview.onNativePointerStatus(false)
                        withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                        attempts = 0
                        while (preview.strokePending() && attempts++ < 100) delay(100)
                        check(!preview.strokePending()) { "Pointer adapter loss left a pending stroke" }
                        val beforeAdapterRedraw = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.invalidateFrame() }
                        attempts = 0
                        while (preview.framesCompleted <= beforeAdapterRedraw && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeAdapterRedraw && preview.frameSignature == beforeAdapterLoss &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                            "Pointer adapter loss cancellation changed preview or selection"
                        }
                        println("Synthetic pointer adapter loss cancellation drawFrame OK")
                        val beforeMarker = preview.frameSignature
                        SwingUtilities.invokeLater { preview.setTool(StrokeTool.MARKER); preview.syntheticMouse(targetCenter.first, targetCenter.second) }
                        attempts = 0
                        while ((preview.frameSignature == beforeMarker || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(!preview.strokePending() && preview.frameSignature != beforeMarker) { "Synthetic marker did not paint: ${preview.lastError}" }
                        val afterMarker = preview.frameSignature
                        val beforeMarkerUndo = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.moveStrokeHistory(false) }
                        attempts = 0
                        while ((preview.framesCompleted <= beforeMarkerUndo || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeMarkerUndo && preview.frameSignature == beforeMarker) { "Marker undo did not restore drawFrame" }
                        val beforeMarkerRedo = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.moveStrokeHistory(true) }
                        attempts = 0
                        while ((preview.framesCompleted <= beforeMarkerRedo || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeMarkerRedo && preview.frameSignature == afterMarker) { "Marker redo did not restore drawFrame" }
                        println("Synthetic marker mouse route and drawFrame undo/redo OK")
                        val beforeLoss = preview.recoveryCount
                        val beforeLossFrames = preview.framesCompleted
                        val selectedBeforeLoss = preview.latestLayerPanel.selectedIndex
                        preview.injectContextLossForSmoke()
                        attempts = 0
                        while ((preview.recoveryCount <= beforeLoss || preview.framesCompleted <= beforeLossFrames) && attempts++ < 150) delay(100)
                        check(preview.recoveryCount > beforeLoss && preview.framesCompleted > beforeLossFrames &&
                            preview.latestLayerPanel.selectedIndex == selectedBeforeLoss &&
                            preview.latestLayerPanel.error?.contains("unsaved preview edits were lost") == true) {
                            "Injected context loss did not recover: ${preview.lastError} ${preview.latestLayerPanel.error}"
                        }
                        val beforeRemove = preview.pointerStatusCount
                        preview.releasePointerForSmoke()
                        attempts = 0
                        while (preview.pointerStatusCount <= beforeRemove && attempts++ < 100) delay(100)
                        check(preview.pointerStatusCount > beforeRemove && !preview.pointerInstalled) { "HWND subclass removal was not acknowledged" }
                        val raceReceiver = RendererPreview()
                        check(withContext(Dispatchers.IO) { NativeSmoke.pointerDestroyDuringInstallForSmoke(raceReceiver) }) {
                            "Window destruction during pending subclass installation failed"
                        }
                        val cookies = mutableListOf<Long>()
                        repeat(16) { i ->
                            val window = java.awt.Frame("Pointer lifecycle smoke")
                            val canvas = java.awt.Canvas()
                            window.add(canvas); window.setSize(20, 20); window.addNotify()
                            val cookie = NativeSmoke.installPointerAdapter(canvas, raceReceiver)
                            cookies += cookie
                            if (i % 2 == 0) NativeSmoke.removePointerAdapter(cookie)
                            window.dispose()
                        }
                        attempts = 0
                        while (cookies.any { NativeSmoke.pointerAdapterRegistered(it) } && attempts++ < 100) delay(100)
                        check(cookies.none { NativeSmoke.pointerAdapterRegistered(it) }) { "Pointer adapter remained registered after window disposal" }
                        raceReceiver.close()
                        println("PSD selection, layer-switch stroke retention, deterministic pending HWND destroy and install/destroy stress, synthetic injected loss recovery and pointer/mouse drawFrame smoke OK; no real pointer or device loss verified")
                    }
                    val before = preview.framesCompleted
                    state.size = androidx.compose.ui.unit.DpSize(1024.dp, 720.dp)
                    delay(3000)
                    check(preview.lastError == null && preview.framesCompleted > before) { "Preview resize failed: ${preview.lastError}" }
                    if (psdSmoke) {
                        val selectedBeforeFailure = preview.latestLayerPanel.selectedIndex
                        SwingUtilities.invokeLater { preview.injectFailedRecoveryForSmoke() }
                        var attempts = 0
                        while (!preview.latestLayerPanel.unavailable && attempts++ < 150) delay(100)
                        val failedPanel = preview.latestLayerPanel
                        check(failedPanel.unavailable && failedPanel.selectedIndex == selectedBeforeFailure &&
                            failedPanel.error?.contains("Synthetic context recovery failure") == true &&
                            inputPreviewLayer(failedPanel) == null && panelNavigationTarget(true, failedPanel, 1) == null &&
                            planSelectionRequest(failedPanel, selectedBeforeFailure ?: -1) == SelectionRequest.IGNORE_UNAVAILABLE) {
                            "Synthetic recovery failure did not publish unavailable state: $failedPanel"
                        }
                        println("Synthetic recovery failure: unavailable panel, input and selection blocked; no real driver failure tested")
                    }
                    preview.setPlaying(false); preview.close()
                    val closed = withContext(Dispatchers.IO) { preview.awaitClosed(10000) }
                    check(closed && (if (psdSmoke) preview.lastError?.contains("Synthetic context recovery failure") == true else preview.lastError == null)) {
                        "Preview close failed: ${preview.lastError}"
                    }
                    println("Compose ${if (triangle) "triangle animation" else "renderer idle"}/resize/close smoke OK; visual output and actual DPI not verified")
                    exitProcess(0)
                } catch (e: Throwable) { e.printStackTrace(); exitProcess(1) }
            }
        }

        // Timeline preview playback loop
        LaunchedEffect(preview, timelinePlaying, exportFps, loopPlayback, loopIn, loopOut) {
            if (!timelinePlaying || preview == null || triangle) return@LaunchedEffect
            val delayMs = (1000L / exportFps.coerceIn(1, 60)).coerceAtLeast(16L)
            var sampleFrames = preview.framesCompleted
            var sampleAt = System.nanoTime()
            // Sprint 25: остановка проигрывания всегда объясняется.
            //
            // Раньше цикл гасил `timelinePlaying` молча — в том числе по условию
            // `latestLayerPanel.unavailable`, которое описывает **панель слоёв**, а не
            // таймлайн. Внешне это выглядело как «Space не переключает воспроизведение»:
            // индикатор мигал на «играет» и сразу возвращался в паузу без причины в журнале.
            fun stopPlayback(reason: String) {
                VtLog.i("play", "воспроизведение остановлено: $reason")
                // Строка статуса — через тот же канал, что и отказы таймлайна: `metadataMessage`
                // объявлен ниже этого эффекта, а `onActionRejected` уже связан с ним.
                preview.onActionRejected?.invoke("Воспроизведение остановлено: $reason")
                setTimelinePlayback(false)
            }
            while (timelinePlaying) {
                delay(delayMs)
                val snap = preview.latestTimelineSnapshot
                if (snap == null) {
                    stopPlayback("снапшот таймлайна ещё не получен")
                    break
                }
                if (snap.frameCount < PlaybackToggle.MIN_FRAMES) {
                    stopPlayback("в таймлайне ${snap.frameCount} кадр(ов), нужно ≥ ${PlaybackToggle.MIN_FRAMES}")
                    break
                }
                val first = loopIn.coerceIn(0, snap.frameCount - 1)
                val last = loopOut.coerceIn(0, snap.frameCount - 1)
                if (first > last) {
                    stopPlayback("пустой диапазон Loop In/Out (in=${loopIn + 1}, out=${loopOut + 1})")
                    break
                }
                if (!loopPlayback && snap.activeIndex >= last) {
                    stopPlayback("достигнут конец диапазона (Out = ${last + 1})")
                    break
                }
                if (!preview.strokePending() && !preview.latestLayerPanel.selecting) {
                    SwingUtilities.invokeLater { preview.advancePlayback(loopPlayback, first, last) }
                }
                val now = System.nanoTime()
                val elapsed = (now - sampleAt) / 1_000_000_000f
                if (elapsed >= 0.5f) {
                    val completed = preview.framesCompleted
                    measuredPlaybackFps = ((completed - sampleFrames).coerceAtLeast(0) / elapsed)
                        .coerceIn(0f, 120f)
                    sampleFrames = completed
                    sampleAt = now
                }
            }
        }

        // --- Studio UI state lives above the window so the global shortcut handler can see it ---
        var tool by remember { mutableStateOf(StrokeTool.BRUSH) }
        val toolHistory = remember(preview) { ToolSessionHistory() }
        var timelineSnap by remember(preview) { mutableStateOf<EditableSessionModel.TimelineSnapshot?>(null) }
        var historyVersion by remember(preview) { mutableIntStateOf(0) }
        var panelRevision by remember(preview) { mutableLongStateOf(0L) }
        var metadataMessage by remember(preview) { mutableStateOf<String?>(null) }
        var metadataBusy by remember(preview) { mutableStateOf(false) }
        var isolatedLayerTab by remember(preview) { mutableStateOf(false) }
        var strokeUndo by remember(preview) { mutableStateOf(false) }
        var strokeRedo by remember(preview) { mutableStateOf(false) }
        var layerPanel by remember(preview) {
            mutableStateOf(
                if (preview == null) LayerPanelState(error = "Native startup failed", unavailable = true) else LayerPanelState()
            )
        }
        val sessionScope = rememberCoroutineScope()

        var studioTool by remember { mutableStateOf(StudioTool.BRUSH) }
        var color by remember { mutableStateOf(StudioColor.DEFAULT_INK) }
        var recentColors by remember { mutableStateOf(listOf(0xFF18181C.toInt(), 0xFFE63434.toInt())) }
        var brushDiameter by remember { mutableStateOf(16f) }
        var strokeOpacity by remember { mutableStateOf(1f) }
        var alphaLock by remember { mutableStateOf(false) }
        var stabilizerEnabled by remember { mutableStateOf(false) }
        var smoothingAmount by remember { mutableStateOf(0.65f) }
        // Движок штриха: интерполяция между сэмплами пера и Taper на входе/выходе мазка.
        var strokeInterpolation by remember { mutableStateOf(StrokeInterpolation.OFF) }
        // Taper одним объектом: конструктор кистей правит вход и выход независимо.
        var taperSpec by remember {
            mutableStateOf(StrokeTaper(enabled = true, entryLength = 18f, exitLength = 18f))
        }
        var brushHardness by remember { mutableStateOf(0.6f) }
        // Smudge: параметры переноса пигмента. Приходят из быстрых пресетов кисти (sprint 23)
        // и применяются к хосту со следующего штриха — readback при этом не нужен.
        var smudgeSettings by remember { mutableStateOf(SmudgeSettings()) }
        // Конструктор кистей: пресет с историей правок, библиотека на диске и QR-обмен.
        var brushLabOpen by remember { mutableStateOf(false) }
        // Настройки (отдельное окно): сейчас раздел «Нажим пера».
        var showSettings by remember { mutableStateOf(false) }
        var pressureSettings by remember { mutableStateOf(PressureSettings.load()) }
        LaunchedEffect(pressureSettings) { preview?.setPressureResponse(pressureSettings) }
        // Ширины доков и высота таймлайна: пользователь двигает их за перетаскиваемые границы.
        var leftDockWidth by remember { mutableStateOf(252.dp) }
        var rightDockWidth by remember { mutableStateOf(268.dp) }
        var timelineTracksHeight by remember { mutableStateOf(TIMELINE_TRACKS_HEIGHT.dp) }
        // «Чистое рисование»: таймлайна нет совсем (выбор режима — в New Project).
        var drawingOnly by remember { mutableStateOf(false) }
        // Sprint 29-fix: в «Чистом рисовании» нет таймлайна — инструменты правки, привязанные к
        // ключам кадра, там бессмысленны и мешали истории слоя. Инструмент гасится сразу, как
        // только проект становится рисовательным (и не включается, пока режим такой).
        LaunchedEffect(drawingOnly) {
            if (drawingOnly && editTool != null) {
                editTool = null
                selection = Selection.NONE
                VtLog.i("edit", "чистое рисование: инструменты правки выключены")
            }
        }
        var labRevision by remember { mutableStateOf(0) }
        var labPresets by remember { mutableStateOf(listOf<BrushPreset>()) }
        var labStatus by remember { mutableStateOf<String?>(null) }
        var labQr by remember { mutableStateOf<QrMatrix?>(null) }
        var labQrText by remember { mutableStateOf("") }
        val brushStore = remember { BrushPresetStore(BrushPresetStore.defaultDirectory()) }
        val brushLab = remember {
            BrushLabState(
                BrushPreset(
                    name = "Ink pen",
                    diameter = 16f,
                    opacity = 1f,
                    hardness = 0.6f,
                    stabilizer = false,
                    stabilizerStrength = 0.65f,
                    interpolation = StrokeInterpolation.OFF,
                    taper = StrokeTaper(enabled = true, entryLength = 18f, exitLength = 18f),
                ),
            )
        }
        // Быстрые пресеты кисти (sprint 23): выбранный чип и состояние «изменено вручную».
        // Пользовательские чипы — сохранённые в библиотеке `.vtbrush` пресеты.
        var quickPresetId by remember { mutableStateOf<String?>(null) }
        // Правка панели применяется к движку штриха сразу: предпросмотр и холст не расходятся.
        val applyPreset: (BrushPreset) -> Unit = { preset ->
            brushDiameter = preset.diameter.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)
            strokeOpacity = preset.opacity.coerceIn(BrushPreset.MIN_OPACITY, 1f)
            brushHardness = preset.hardness
            stabilizerEnabled = preset.stabilizer
            smoothingAmount = preset.stabilizerStrength
            strokeInterpolation = preset.interpolation
            taperSpec = preset.taper
            if (preset.tool.isPainting) studioTool = preset.tool
        }
        // Библиотеку пресетов читаем один раз при старте: без этого меню кистей в верхней
        // строке было пустым до первого открытия конструктора.
        LaunchedEffect(brushStore) {
            labPresets = runCatching { brushStore.list() }.getOrDefault(emptyList())
        }
        var camera by remember { mutableStateOf(CameraState(1f, 0f, 0f, 0f, false, false)) }
        var onionSkin by remember { mutableStateOf(true) }
        // Расширенная калька: кадры до/после, непрозрачность, затухание и тинты (превью-оверлей).
        var onionSettings by remember { mutableStateOf(OnionSkinSettings(enabled = true)) }
        // Качество рендера во время Play: 100 % на паузе, Auto/75/50 в воспроизведении.
        var playResolution by remember { mutableStateOf(PlayResolution.AUTO) }
        var sceneName by remember { mutableStateOf("Scene 1") }
        var collapsedGroups by remember { mutableStateOf(setOf<Int>()) }
        var showStart by remember { mutableStateOf(!smoke && !triangle && initialPsdPath == null) }
        var newProjectOpen by remember { mutableStateOf(false) }
        var showShortcuts by remember { mutableStateOf(false) }
        // Единый реестр горячих клавиш: действия, контексты, переназначение и JSON-профиль.
        val shortcuts = remember {
            ShortcutRegistry().also { reg ->
                val applied = reg.load()
                VtLog.i("keys", "профиль горячих клавиш: применено привязок $applied")
                // Полная сводка профиля в логе: видно, сколько действий перенастроено и какие
                // комбинации перекрыты. Без этого «хоткей не работает» не отличить от
                // «комбинацию забрало другое действие».
                VtLog.i("keys", reg.profileSummary())
            }
        }
        var hotkeyRevision by remember { mutableStateOf(0) }
        var hotkeyCapture by remember { mutableStateOf<ActionId?>(null) }
        var showAbout by remember { mutableStateOf(false) }
        // Ввод текста учитывается по идентификаторам полей, а не одним флагом: порядок событий
        // фокуса не гарантирован, и «потеря фокуса» одним полем гасила ввод в другом
        // (буквенные хоткеи срабатывали вместо набора имени проекта).
        val textFocus = remember { TextFieldFocusTracker() }
        val onInputFocus: (String, Boolean) -> Unit = { id, focused ->
            if (textFocus.set(id, focused)) {
                VtLog.i(
                    "keys",
                    "ввод ${if (textFocus.editing) "начат" else "закончен"}: полей ${textFocus.focusedCount} ($id=$focused)",
                )
            }
        }
        // Закрытие окна нового проекта не всегда присылает потерю фокуса: «залипшее» поле
        // глушило бы буквенные хоткеи до конца сессии. Сбрасываем его поля по префиксу.
        androidx.compose.runtime.LaunchedEffect(newProjectOpen) {
            if (!newProjectOpen && textFocus.clearPrefix("np.")) {
                VtLog.i("keys", "ввод сброшен: окно нового проекта закрыто")
            }
        }
        var projectName by remember { mutableStateOf("Без названия") }
        var projectConfig by remember { mutableStateOf(NewProjectConfig()) }
        var recentProjects by remember {
            mutableStateOf(
                runCatching { RecentProjectsStore.load() }
                    .getOrDefault(emptyList<RecentProjectEntry>())
                    // Файл могли удалить или перенести: такая карточка всё равно не откроется.
                    .filter { runCatching { java.nio.file.Files.isRegularFile(Path.of(it.path)) }.getOrDefault(true) }
            )
        }
        // Спринт 33: окно двигает система — стартовый экран и холст не обновляются, пока идёт
        // жест (`WM_ENTERSIZEMOVE`…`WM_EXITSIZEMOVE` либо ручной перенос заголовка).
        var windowDragging by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            while (true) {
                val dragging = WindowGestureState.active
                if (dragging != windowDragging) {
                    windowDragging = dragging
                    if (!dragging && WindowDragPause.deferred > 0) {
                        VtLog.i("render", "${WindowDragPause.describe()} — обновления возобновлены")
                        WindowDragPause.resetForTest()
                    }
                }
                delay(80)
            }
        }
        var pendingProject by remember { mutableStateOf<NewProjectConfig?>(null) }
        var pendingPsdOpen by remember { mutableStateOf<String?>(null) }
        var pendingProjectFile by remember { mutableStateOf<String?>(null) }
        var documentLoading by remember { mutableStateOf(false) }
        var waitingForFirstFrame by remember { mutableStateOf(false) }
        // Стартовая заставка: показываем лого, пока не готовы устройство, шейдеры и первый кадр.
        var startupReady by remember { mutableStateOf(false) }
        var warmupStage by remember { mutableStateOf("Инициализация библиотек…") }
        var warmupProgress by remember { mutableFloatStateOf(0.15f) }
        var pendingRecentPath by remember { mutableStateOf<String?>(null) }
        var pendingRecentTitle by remember { mutableStateOf<String?>(null) }

        fun editorReady(): Boolean {
            val p = preview ?: return false
            return p.isInteractiveSession && !p.strokePending() && !p.latestLayerPanel.selecting && !metadataBusy
        }

        fun selectTool(chosen: StudioTool) {
            studioTool = chosen
            val p = previewRef.get()
            p?.setStudioTool(chosen)
            chosen.strokeTool?.let { p?.setTool(it); tool = it }
        }

        var pieOpen by remember { mutableStateOf(false) }
        // Вращение холста от колеса применяется не чаще ~30 раз в секунду. Раньше каждый
        // пиксель движения курсора запускал полный пересчёт кадра на большом PSD, и окно
        // выглядело зависшим.
        val pieRotationMilli = remember { java.util.concurrent.atomic.AtomicInteger(0) }
        val pieRotateTimer = remember(preview) {
            // 16 мс: вращение выглядело «20 fps» при интервале 33 мс и перекраске UI на тик.
            javax.swing.Timer(16) { _ ->
                val milli = pieRotationMilli.getAndSet(0)
                if (milli != 0) previewRef.get()?.rotateCameraBy(milli / 1000f)
            }.apply { isRepeats = true }
        }
        val pieMenu = remember {
            PieMenuController(
                // Пирог-меню создаётся один раз (`remember` без ключей), поэтому все
                // обращения идут через previewRef: иначе после старта в замыкании
                // навсегда остаётся `null` и Undo/Redo из меню «не работают».
                onPick = { action ->
                    val p = previewRef.get()
                    when (action) {
                        PieAction.BRUSH -> selectTool(StudioTool.BRUSH)
                        PieAction.MARKER -> selectTool(StudioTool.MARKER)
                        PieAction.ERASER -> selectTool(StudioTool.ERASER)
                        PieAction.EYEDROPPER -> selectTool(StudioTool.EYEDROPPER)
                        PieAction.UNDO -> p?.undoSmart(false)
                        PieAction.REDO -> p?.undoSmart(true)
                        PieAction.ROTATE_LEFT -> p?.rotateCameraBy(-15f)
                        PieAction.ROTATE_RIGHT -> p?.rotateCameraBy(15f)
                        PieAction.RESET -> p?.resetCamera()
                    }
                },
                // Свободное вращение: холст поворачивается на угол, который курсор обвёл
                // вокруг центра. Угол копится и применяется таймером, а не на каждое событие.
                onRotate = { delta -> pieRotationMilli.addAndGet((delta * 1000f).toInt()) },
            )
        }

        fun stepFrame(delta: Int) {
            val p = preview ?: return
            if (!editorReady() || timelinePlaying) return
            p.applyTimelineAction(
                if (delta < 0) RendererPreview.WorkingTimelineAction.PREVIOUS
                else RendererPreview.WorkingTimelineAction.NEXT,
            )
        }

        // Троттлинг строк «воспроизведение отклонено»: удержание Space не заливает журнал.
        val playbackThrottle = remember { PlaybackLogThrottle() }
        /**
         * Число кадров для решения о проигрывании.
         *
         * Раньше брался только `preview.latestTimelineSnapshot`: на старте он ещё `null`,
         * поэтому Space отклонялся как «0 кадров», хотя ролик уже открыт. Теперь берём
         * максимум из снапшота превью и состояния панели таймлайна.
         */
        fun playbackFrameCount(): Int = PlaybackToggle.frameCount(
            snapshot = preview?.latestTimelineSnapshot?.frameCount,
            panel = timelineSnap?.frameCount,
        )
        /**
         * Переключение воспроизведения — одно для Space, кнопки Play и пункта меню.
         *
         * Здесь только побочные эффекты; само решение (старт/пауза/отказ и текст причины)
         * принимает [PlaybackToggle], поэтому клавиша и кнопка не могут разойтись в поведении.
         */
        fun toggleTimelinePlay(source: String = "UI") {
            val p = preview
            val frames = playbackFrameCount()
            val decision = PlaybackToggle.decide(
                playing = timelinePlaying,
                textInput = false,
                hasPreview = p != null,
                interactive = p?.isInteractiveSession == true,
                strokePending = p?.strokePending() == true,
                frameCount = frames,
            )
            when (decision.intent) {
                PlaybackIntent.START -> {
                    setTimelinePlayback(true)
                    playbackThrottle.reset()
                    VtLog.i(
                        "play",
                        "$source → воспроизведение: старт, кадров=$frames, fps=$exportFps, loop=$loopPlayback",
                    )
                }
                PlaybackIntent.STOP -> {
                    setTimelinePlayback(false)
                    playbackThrottle.reset()
                    VtLog.i("play", "$source → воспроизведение: пауза")
                }
                else -> {
                    // Отказ виден и в журнале (с троттлингом), и в строке статуса — раньше
                    // Space молча ничего не делал, и причина была неотличима от «не дошло».
                    if (playbackThrottle.allow("${decision.reason}", System.currentTimeMillis())) {
                        VtLog.w("play", "$source → воспроизведение отклонено: ${decision.reason}")
                    }
                    decision.reason?.let { metadataMessage = "Воспроизведение: $it" }
                }
            }
        }

        /**
         * Дешёвый признак «документ изменился» для автосейва.
         *
         * Полноценного dirty-флага в модели нет, а обходить всю историю штрихов на каждом
         * тике дорого. Берём дешёвые, но чувствительные к правкам величины: число кадров,
         * активный кадр, версию истории и настройки таймлайна. Ошибиться это может только в
         * сторону «лишняя запись» (настройка таймлайна), а не в сторону потери правок.
         */
        fun autosaveToken(): String =
            "${timelineSnap?.frameCount}:${timelineSnap?.activeIndex}:${historyVersion}:${timelineSettings.hashCode()}"

        // Sprint 26, блок 5: фоновый автосейв.
        //
        // Пишем ТОЛЬКО когда у документа есть валидный путь после первого реального сохранения
        // (AutosavePolicy). Запись идёт через нативный saveProject (свой рабочий поток) и
        // никогда не ждёт штрих: при `strokePending` тик просто пропускается.
        LaunchedEffect(preview) {
            var lastToken = autosaveToken()
            while (true) {
                delay(AutosavePolicy.INTERVAL_MS)
                val p = preview ?: continue
                val path = p.activeProjectPath ?: continue
                val token = autosaveToken()
                val decision = AutosavePolicy.decide(
                    projectPath = path,
                    dirty = token != lastToken || autosaveLastAtMs == 0L,
                    sinceLastSaveMs = System.currentTimeMillis() - autosaveLastAtMs,
                    strokePending = p.strokePending(),
                    playing = timelinePlaying,
                    documentLoading = documentLoading,
                )
                if (!decision.shouldSave) {
                    if (autosaveWrites == 0 && autosaveLastAtMs == 0L) {
                        VtLog.i("autosave", "автосейв ждёт: ${decision.reason}")
                    }
                    continue
                }
                val recovery = AutosavePolicy.recoveryPathFor(path)
                runCatching { java.nio.file.Files.createDirectories(recovery.parent) }
                lastToken = token
                autosaveLastAtMs = System.currentTimeMillis()
                // Sidecar настроек — в IO-пуле: на EDT не должно быть файловых операций,
                // а сам проект пишет нативный saveProject на своём рабочем потоке.
                withContext(Dispatchers.IO) { TimelineSettingsStore.write(recovery, timelineSettings, editPayloads, fxStack, symbols) }
                p.saveProject(recovery.toAbsolutePath().toString()) { failure ->
                    if (failure == null) {
                        autosaveWrites++
                        VtLog.i("autosave", "записан recovery #$autosaveWrites: ${recovery.fileName}")
                    } else {
                        VtLog.w("autosave", "recovery не записан: $failure")
                    }
                }
            }
        }

        // Восстановление после сбоя: если рядом с проектом есть более свежий recovery-файл,
        // показываем баннер (данные не подменяем молча — решение за пользователем).
        LaunchedEffect(preview) {
            val p = preview ?: return@LaunchedEffect
            val path = p.activeProjectPath ?: return@LaunchedEffect
            recoveryCandidate = AutosavePolicy.restoreCandidate(path)
            recoveryCandidate?.let { VtLog.w("recovery", "найден несохранённый вариант: $it") }
        }

        fun startNewProject(config: NewProjectConfig) {
            val validated = config.validated()
            setTimelinePlayback(false)
            exportFps = validated.fps
            projectConfig = validated
            projectName = validated.name
            drawingOnly = validated.isDrawingOnly
            newProjectOpen = false
            showStart = false
            pendingProject = validated
            pendingPsdOpen = null
            pendingProjectFile = null
        }

        fun choosePsd() {
            val p = preview ?: return
            if (metadataBusy || p.strokePending()) {
                // Раньше здесь был тихий return: нажатие «Open» ничего не делало и выглядело
                // как «PSD не открывается».
                metadataMessage = "Открытие отложено: идёт другая операция с документом"
                VtLog.w("open", "choosePsd отложен: metadataBusy=$metadataBusy stroke=${p.strokePending()}")
                return
            }
            setTimelinePlayback(false)
            val chosen = SystemFileDialogs.open(
                "Open PSD document",
                listOf(FileFilterSpec.of("Photoshop PSD (*.psd)", "*.psd")),
            )
            if (chosen != null) {
                pendingPsdOpen = chosen.toAbsolutePath().toString()
                pendingProjectFile = null
                pendingRecentPath = chosen.toAbsolutePath().toString()
                pendingRecentTitle = chosen.fileName.toString()
                showStart = false
            }
        }

        fun openRecent(entry: RecentProjectEntry) {
            pendingRecentPath = entry.path
            pendingRecentTitle = entry.title
            showStart = false
            // Одна и та же карточка открывает и PSD, и проект .vtproj — по расширению.
            if (entry.path.endsWith(".vtproj", ignoreCase = true)) {
                pendingProjectFile = entry.path
                pendingPsdOpen = null
            } else {
                pendingPsdOpen = entry.path
                pendingProjectFile = null
            }
        }

        /** Можно ли сейчас писать проект: интерактивная сессия, нет штриха и занятости. */
        fun projectSaveReady(): Boolean {
            val p = preview ?: return false
            return p.isInteractiveSession && !metadataBusy && !p.strokePending()
        }

        /** Диалог «Сохранить проект как…»: файл .vtproj, имя по умолчанию из названия проекта. */
        fun chooseProjectSave(): Path? {
            val base = projectName.ifBlank { "Untitled" }.replace(Regex("[\\\\/:*?\"<>|]"), "-")
            val chosen = SystemFileDialogs.save(
                title = "Save VibeToon project",
                defaultExtension = EditableSessionModel.PROJECT_EXTENSION,
                suggestedName = base,
                filters = listOf(
                    FileFilterSpec.of(
                        "VibeToon project (*.${EditableSessionModel.PROJECT_EXTENSION})",
                        "*.${EditableSessionModel.PROJECT_EXTENSION}",
                    ),
                ),
            ) ?: return null
            return SystemFileDialogs.withExtension(chosen, EditableSessionModel.PROJECT_EXTENSION)
        }

        /** Сохраняет проект; после успеха путь запоминается и попадает в «недавние». */
        fun saveProjectTo(path: Path) {
            val p = preview ?: return
            metadataMessage = "Saving project…"
            p.saveProject(path.toAbsolutePath().toString()) { failure ->
                if (failure != null) {
                    metadataMessage = "Save failed: $failure"
                } else {
                    projectName = path.fileName.toString().removeSuffix(".vtproj")
                    metadataMessage = "Project saved: ${path.fileName}"
                    // Sprint 26: настройки таймлайна едут рядом с проектом; автосейв включается
                    // именно с этого момента (у документа появился валидный путь и имя).
                    TimelineSettingsStore.write(path, timelineSettings, editPayloads, fxStack, symbols)
                    AutosavePolicy.clearRecovery(path.toAbsolutePath().toString())
                    recoveryCandidate = null
                    autosaveLastAtMs = System.currentTimeMillis()
                    VtLog.i("save", "автосейв разрешён: ${path.toAbsolutePath()}")
                    val title = path.fileName.toString().removeSuffix(".vtproj")
                    val size = p.canvasSize()
                    p.captureThumbnail { thumb ->
                        if (size != null) {
                            recentProjects = runCatching {
                                RecentProjectsStore.record(
                                    path.toAbsolutePath().toString(), title, size.first, size.second, thumb,
                                )
                            }.getOrDefault(recentProjects)
                        }
                    }
                }
            }
        }

        fun saveProjectAs() {
            if (!projectSaveReady()) return
            chooseProjectSave()?.let { saveProjectTo(it) }
        }

        /** Ctrl+S: пишем в уже известный путь, иначе спрашиваем. */
        fun saveProjectQuick() {
            if (!projectSaveReady()) return
            val existing = preview?.activeProjectPath
            if (existing != null) saveProjectTo(Path.of(existing)) else saveProjectAs()
        }

        fun chooseProjectOpen() {
            val chosen = SystemFileDialogs.open(
                "Open VibeToon project",
                listOf(
                    FileFilterSpec.of(
                        "VibeToon project (*.${EditableSessionModel.PROJECT_EXTENSION})",
                        "*.${EditableSessionModel.PROJECT_EXTENSION}",
                    ),
                ),
            ) ?: return
            val file = chosen.toAbsolutePath().toString()
            pendingProjectFile = file
            pendingPsdOpen = null
            pendingRecentPath = file
            pendingRecentTitle = chosen.fileName.toString().removeSuffix(".${EditableSessionModel.PROJECT_EXTENSION}")
            showStart = false
        }

        fun chooseMetadata(save: Boolean): Path? {
            return if (save) {
                SystemFileDialogs.save("Save metadata to a private trusted folder (new file)", "json")
            } else {
                SystemFileDialogs.open("Load metadata from a private trusted folder")
            }
        }

        fun currentSessionReady(): Boolean {
            val p = preview ?: return false
            if (p.strokePending() || timelinePlaying) return false
            toolHistory.sync(p.currentDocumentId, p.latestLayerPanel, tool)
            historyVersion++
            return toolHistory.snapshot() != null
        }

        fun saveMetadata() {
            if (!currentSessionReady()) return
            val path = chooseMetadata(true) ?: return
            if (!currentSessionReady()) return
            val snapshot = toolHistory.snapshot() ?: return
            val p = preview ?: return
            if (!p.lockOperations()) return
            metadataBusy = true
            sessionScope.launch {
                try {
                    withContext(Dispatchers.IO) { SessionStateFile.saveAtomicNew(path, snapshot) }
                    metadataMessage = "Metadata saved (new file; tool & layer metadata)"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    metadataMessage = "Metadata save failed: ${diagnosticDetail(e)}"
                } finally {
                    p.unlockOperations()
                    metadataBusy = false
                }
            }
        }

        fun loadMetadata() {
            if (!currentSessionReady()) return
            val path = chooseMetadata(false) ?: return
            if (!currentSessionReady()) return
            val baseline = toolHistory.snapshot() ?: return
            val p = preview ?: return
            if (!p.lockOperations()) return
            val baselineRevision = panelRevision
            metadataBusy = true
            sessionScope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) { SessionStateFile.load(path) }
                    if (panelRevision != baselineRevision || !currentSessionReady() || toolHistory.snapshot() != baseline) {
                        metadataMessage = "Metadata not applied: preview state changed or stroke active"
                    } else {
                        val restored = toolHistory.restore(saved)
                        if (restored == null) {
                            metadataMessage = "Metadata not applied: document, layers or selection differ"
                        } else {
                            tool = restored
                            preview?.setTool(restored)
                            metadataMessage = "Tool restored"
                        }
                        historyVersion++
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    metadataMessage = "Metadata load failed: ${diagnosticDetail(e)}"
                } finally {
                    p.unlockOperations()
                    metadataBusy = false
                }
            }
        }

        fun exportSession(format: ExportFormat, range: com.vibetoon.desktop.export.ExportFrameRange? = null) {
            val p = preview ?: return
            if (metadataBusy || timelinePlaying || p.strokePending()) return
            val ext = format.name.lowercase()
            // Сводка перед экспортом: формат, разрешение, диапазон, число кадров и расчётная
            // длительность (для GIF — по квантованным задержкам GifTiming). Та же строка уходит
            // в журнал `[export]`, поэтому «что экспортировали» видно и в логе, и в статусе.
            val summary = com.vibetoon.desktop.export.ExportSummaryBuilder.build(
                format = format,
                fps = exportFps,
                range = range,
                frameCount = p.latestTimelineSnapshot?.frameCount ?: 1,
                canvas = p.canvasSize(),
            )
            val rangeText = summary.range.summary(summary.timelineFrames)
            VtLog.i("export", "сводка: ${summary.headline()}")
            summary.gifNote?.let { VtLog.i("export", it) }
            val chosen = SystemFileDialogs.save(
                title = "Export ${format.name} · $rangeText (new file; includes working strokes & visibility)",
                defaultExtension = ext,
                filters = listOf(FileFilterSpec.of("${format.name} (*.$ext)", "*.$ext")),
            ) ?: return
            if (p.strokePending()) return
            var out = chosen
            if (!out.fileName.toString().lowercase().endsWith(".$ext")) {
                out = out.resolveSibling("${out.fileName}.$ext")
            }
            metadataBusy = true
            if (!p.exportWorkingSession(format, exportFps, out, range) { result ->
                    metadataBusy = false
                    metadataMessage = when (result) {
                        is ExportResult.Success -> {
                            // Пометка об аппроксимации задержки GIF видна и в журнале, и в статусе:
                            // экспорт не блокируется, но пользователь знает про квантование.
                            result.note?.let { VtLog.i("export", it) }
                            listOf(
                                "Exported ${result.frameCount} frame(s) to ${result.path.fileName} " +
                                    "(${format.name} @ $exportFps FPS, $rangeText)",
                                result.note,
                            ).filterNotNull().joinToString(" · ")
                        }
                        is ExportResult.Failure -> (listOf(result.message) + result.details).joinToString(" · ")
                    }
                }) {
                metadataBusy = false
                metadataMessage = "Export could not start: preview is busy"
            }
        }

        /**
         * Отмена/повтор из любого входа (хоткей, пирог-меню, кнопка).
         *
         * Одно место для всех входов: раньше Compose-клавиши, AWT-диспетчер, пост-процессор
         * и глобальный слушатель могли выполнить одно нажатие по-разному.
         *
         * Читает актуальный указатель ([previewRef]), а не захваченное значение `preview`:
         * этот метод вызывают и обработчики, созданные до готовности рендерера. Раньше
         * такой обработчик видел `null` и просил «подождать превью», хотя холст уже работал.
         */
        fun dispatchHistoryAction(action: ActionId): Boolean {
            when (historyDispatch.submit(action, ::runHistoryCommand)) {
                DeferredHistoryDispatch.Outcome.EXECUTED -> Unit
                DeferredHistoryDispatch.Outcome.DEFERRED -> {
                    deferredCount = historyDispatch.pending
                    VtLog.i("keys", "${action.name}: история ещё не готова — команда отложена " +
                        "(в очереди ${historyDispatch.pending}, выполнится сама)")
                }
                DeferredHistoryDispatch.Outcome.DROPPED -> VtLog.w(
                    "keys",
                    "${action.name}: очередь отложенных команд переполнена — нажатие не сохранено",
                )
            }
            return true
        }

        fun runAction(action: ActionId): Boolean {
            val p = previewRef.get()
            when (action) {
                ActionId.UNDO -> dispatchHistoryAction(ActionId.UNDO)
                ActionId.REDO -> dispatchHistoryAction(ActionId.REDO)
                ActionId.SAVE -> saveProjectQuick()
                ActionId.SAVE_AS -> saveProjectAs()
                ActionId.NEW_PROJECT -> newProjectOpen = true
                ActionId.OPEN_PSD -> choosePsd()
                ActionId.SETTINGS -> showSettings = true
                ActionId.RESET_VIEW -> { p?.resetCamera() ?: return false }
                ActionId.HELP -> showShortcuts = true
                ActionId.TOOL_BRUSH -> selectTool(StudioTool.BRUSH)
                ActionId.TOOL_MARKER -> selectTool(StudioTool.MARKER)
                ActionId.TOOL_ERASER -> selectTool(StudioTool.ERASER)
                ActionId.TOOL_EYEDROPPER -> selectTool(StudioTool.EYEDROPPER)
                ActionId.TOOL_HAND -> selectTool(StudioTool.HAND)
                ActionId.TOOL_ZOOM -> selectTool(StudioTool.ZOOM)
                ActionId.CANCEL_TOOL -> selectTool(StudioTool.BRUSH)
                ActionId.BRUSH_SMALLER -> brushDiameter = (brushDiameter * 0.85f).coerceAtLeast(MIN_BRUSH_DIAMETER)
                ActionId.BRUSH_LARGER -> brushDiameter = (brushDiameter * 1.15f).coerceAtMost(MAX_BRUSH_DIAMETER)
                ActionId.ZOOM_IN -> { p?.zoomBy(1.25f) ?: return false }
                ActionId.ZOOM_OUT -> { p?.zoomBy(1f / 1.25f) ?: return false }
                ActionId.PLAY_TOGGLE -> toggleTimelinePlay()
                ActionId.HOLD_FRAME -> p?.applyTimelineAction(RendererPreview.WorkingTimelineAction.HOLD) ?: return false
                ActionId.FRAME_PREV -> stepFrame(-1)
                ActionId.FRAME_NEXT -> stepFrame(1)
            }
            VtLog.i("keys", "действие ${action.name} (${action.title})")
            return true
        }

        fun handleKey(event: KeyEvent): Boolean {
            if (event.type != KeyEventType.KeyDown) return false
            // Здесь остаётся только Escape для наших Compose-оверлеев. Все остальные клавиши
            // разбирает ровно один маршрут — AWT-диспетчер (handleAwtKey): две маршрутизации
            // на одно нажатие давали двойной undo и «два разных» поведения одного хоткея.
            if (newProjectOpen || showShortcuts) {
                if (event.key == Key.Escape) {
                    newProjectOpen = false
                    showShortcuts = false
                    return true
                }
            }
            return false
        }

        // Тяжёлый AWT-компонент (холст) забирает клавиатуру мимо Compose, поэтому горячие клавиши
        // обрабатываются ещё и по «сырому» java.awt.event.KeyEvent. Класс Compose KeyEvent из него
        // строить нельзя: конструктор KeyEvent(awt) даёт объект, который падает в getType
        // (ClassCastException в InternalKeyEvent). Поэтому здесь отдельная таблица по AWT-кодам.
        fun handleAwtKey(event: java.awt.event.KeyEvent): Boolean {
            if (event.id != java.awt.event.KeyEvent.KEY_PRESSED) return false
            // Код берём раскладко-независимый: при русской раскладке Windows отдаёт для
            // буквенных клавиш коды вне VK, и Ctrl+Z/Y/S/N/O молча не находили действие.
            val code = layoutKeyCode(event)
            if (code == 0) return false
            // Модификаторы сами по себе — не комбинация: иначе Ctrl-Ctrl что-нибудь запускал.
            if (code == java.awt.event.KeyEvent.VK_CONTROL || code == java.awt.event.KeyEvent.VK_SHIFT ||
                code == java.awt.event.KeyEvent.VK_ALT || code == java.awt.event.KeyEvent.VK_META ||
                code == java.awt.event.KeyEvent.VK_WINDOWS) {
                return false
            }
            val chord = KeyChord(code, ctrl = event.isControlDown, shift = event.isShiftDown, alt = event.isAltDown)
            if (hotkeyCapture != null) {
                val target = hotkeyCapture ?: return false
                hotkeyCapture = null
                if (code != java.awt.event.KeyEvent.VK_ESCAPE) {
                    shortcuts.assign(target, listOf(chord))
                    shortcuts.save()
                    metadataMessage = "${target.title}: ${chord.display()}"
                    VtLog.i("keys", "переназначено ${target.name} -> ${chord.token()}")
                }
                hotkeyRevision++
                return true
            }
            // Space — отдельная ветка ПЕРЕД общим разбором.
            //
            // Первопричина бага sprint 23: Space не запускал воспроизведение, хотя Ctrl+S/Ctrl+Z
            // доходили. Все три пути доставки клавиш (диспетчер, пост-процессор, глобальный
            // слушатель) отдают в общий разбор только Ctrl-комбинации, а не-Ctrl клавиши идут
            // единственным путём — и там Space мог тихо потеряться дважды:
            //   * `resolve()` в режиме `inTextField` отбрасывает действия без `worksInText`
            //     (PLAY_TOGGLE такой), а флаг ввода оставался «залипшим» после того, как поле
            //     с фокусом исчезло из композиции (док пересобрался) — тогда Space умирал
            //     до конца сессии, а Ctrl-хоткеи продолжали работать: они `worksInText = true`;
            //   * `popupOpen` (пирог-меню) гасит все не-GLOBAL действия, то есть и Space.
            // Поэтому: пока идёт настоящий ввод текста — ничего не делаем (пробел печатается),
            // иначе пробуем воспроизведение и говорим в журнал, почему не вышло.
            if (code == java.awt.event.KeyEvent.VK_SPACE && !event.isControlDown && !event.isAltDown &&
                !event.isShiftDown
            ) {
                val p = preview
                val snapshot = p?.latestTimelineSnapshot
                val frames = PlaybackToggle.frameCount(snapshot?.frameCount, timelineSnap?.frameCount)
                val decision = PlaybackToggle.decide(
                    playing = timelinePlaying,
                    textInput = textFocus.editing,
                    hasPreview = p != null,
                    interactive = p?.isInteractiveSession == true,
                    strokePending = p?.strokePending() == true,
                    frameCount = frames,
                )
                // Поле ввода: пробел печатается как обычно, воспроизведение не трогаем.
                if (decision.intent == PlaybackIntent.TEXT_INPUT) return false
                toggleTimelinePlay("Space")
                VtLog.i(
                    "keys",
                    "Space → воспроизведение: ${decision.actionText()}, playing=$timelinePlaying, " +
                        "кадров=$frames, active=${snapshot?.activeIndex ?: -1}",
                )
                // Клавишу забираем себе в любом случае: иначе пробел улетел бы в сфокусированную
                // кнопку Compose и «нажимал» её вместо переключения.
                return true
            }
            // Единая маршрутизация через реестр действий. Ниже остаётся резервный разбор для
            // клавиш, которых в реестре нет (и он же работает, если профиль сломан).
            val resolved = shortcuts.resolve(chord, inTextField = textFocus.editing, popupOpen = pieOpen)
            if (resolved != null) {
                VtLog.i("keys", "${chord.token()} → ${resolved.name} (${chord.display()})")
                if (runAction(resolved)) return true
                // Действие найдено, но не выполнено (нет превью/документа/контекста).
                // Раньше нажатие просто уходило в резервную таблицу и там иногда срабатывало
                // вторым путём — теперь отказ виден в логе и не размывается.
                VtLog.w("keys", "${resolved.name} нажат, но не выполнен (нет контекста/документа)")
            } else if (event.isControlDown || event.isAltDown) {
                // Видимая причина «ctrl+клавиша не работает»: клавиша дошла, но привязки нет.
                VtLog.w("keys", "нет действия для ${chord.token()} (${chord.display()}), текст=${textFocus.editing}")
            }
            val p = preview
            if (newProjectOpen || showShortcuts) {
                if (event.keyCode == java.awt.event.KeyEvent.VK_ESCAPE) {
                    newProjectOpen = false
                    showShortcuts = false
                    return true
                }
                return false
            }
            val ctrl = event.isControlDown
            val shift = event.isShiftDown
            // Ctrl-комбинации работают всегда, даже если фокус в текстовом поле: раньше
            // «залипший» флаг textEditing убивал Ctrl+Z/Y/S/N/O целиком, и это выглядело
            // как «снова не работает undo/redo».
            if (ctrl) {
                return when (code) {
                    java.awt.event.KeyEvent.VK_N -> { newProjectOpen = true; true }
                    java.awt.event.KeyEvent.VK_O -> { choosePsd(); true }
                    java.awt.event.KeyEvent.VK_S -> { if (shift) saveProjectAs() else saveProjectQuick(); true }
                    java.awt.event.KeyEvent.VK_COMMA -> { showSettings = true; true }
                    // Тот же путь, что и у реестра горячих клавиш: команда не теряется,
                    // если превью ещё создаётся.
                    java.awt.event.KeyEvent.VK_Z -> {
                        dispatchHistoryAction(if (shift) ActionId.REDO else ActionId.UNDO); true
                    }
                    java.awt.event.KeyEvent.VK_Y -> { dispatchHistoryAction(ActionId.REDO); true }
                    java.awt.event.KeyEvent.VK_0 -> { p?.resetCamera(); true }
                    else -> false
                }
            }
            if (textFocus.editing) return false
            return when (code) {
                java.awt.event.KeyEvent.VK_OPEN_BRACKET -> {
                    brushDiameter = (brushDiameter * 0.85f).coerceAtLeast(MIN_BRUSH_DIAMETER); true
                }
                java.awt.event.KeyEvent.VK_CLOSE_BRACKET -> {
                    brushDiameter = (brushDiameter * 1.15f).coerceAtMost(MAX_BRUSH_DIAMETER); true
                }
                java.awt.event.KeyEvent.VK_LEFT -> { stepFrame(-1); true }
                java.awt.event.KeyEvent.VK_RIGHT -> { stepFrame(1); true }
                java.awt.event.KeyEvent.VK_SPACE -> { toggleTimelinePlay(); true }
                java.awt.event.KeyEvent.VK_EQUALS, java.awt.event.KeyEvent.VK_PLUS,
                java.awt.event.KeyEvent.VK_ADD -> { p?.zoomBy(1.25f); true }
                java.awt.event.KeyEvent.VK_MINUS, java.awt.event.KeyEvent.VK_SUBTRACT -> {
                    p?.zoomBy(1f / 1.25f); true
                }
                java.awt.event.KeyEvent.VK_0, java.awt.event.KeyEvent.VK_NUMPAD0 -> {
                    p?.setCameraZoom(1f); true
                }
                java.awt.event.KeyEvent.VK_F1 -> { showShortcuts = true; true }
                java.awt.event.KeyEvent.VK_ESCAPE -> {
                    // Sprint 29: Esc сначала сбрасывает инструмент правки (жест отменяется
                    // `RendererPreview`), и только потом возвращает кисть — иначе «нажал Esc,
                    // а инструмент остался» выглядело бы как зависший курсор.
                    if (editTool != null) {
                        editTool = EditToolRack.escape(editTool)
                        VtLog.i("edit", "Esc: инструмент правки сброшен")
                    } else {
                        selectTool(StudioTool.BRUSH)
                    }
                    true
                }
                // Sprint 29, блок 2: хоткеи инструментов правки — та же таблица, что у
                // `EditTool.fromLetter`; при вводе текста ветка не достигается (проверка выше).
                java.awt.event.KeyEvent.VK_V -> {
                    editTool = EditToolRack.toggle(editTool, EditToolSlot.TRANSFORM)
                    VtLog.i("edit", "V → ${editTool?.name ?: "выключено"}")
                    true
                }
                java.awt.event.KeyEvent.VK_G -> {
                    editTool = EditToolRack.toggle(editTool, EditToolSlot.MESH)
                    VtLog.i("edit", "G → ${editTool?.name ?: "выключено"}")
                    true
                }
                java.awt.event.KeyEvent.VK_F -> {
                    editTool = EditToolRack.toggle(editTool, EditToolSlot.WARP)
                    VtLog.i("edit", "F → ${editTool?.name ?: "выключено"}")
                    true
                }
                java.awt.event.KeyEvent.VK_X -> {
                    editTool = EditToolRack.subMode(editTool, EditTool.SCALE)
                    true
                }
                java.awt.event.KeyEvent.VK_R -> {
                    editTool = EditToolRack.subMode(editTool, EditTool.ROTATE)
                    true
                }
                java.awt.event.KeyEvent.VK_B -> { selectTool(StudioTool.BRUSH); true }
                java.awt.event.KeyEvent.VK_M -> { selectTool(StudioTool.MARKER); true }
                java.awt.event.KeyEvent.VK_E -> { selectTool(StudioTool.ERASER); true }
                java.awt.event.KeyEvent.VK_I -> { selectTool(StudioTool.EYEDROPPER); true }
                java.awt.event.KeyEvent.VK_H -> { selectTool(StudioTool.HAND); true }
                java.awt.event.KeyEvent.VK_Z -> { selectTool(StudioTool.ZOOM); true }
                else -> false
            }
        }

        // Окно нужно и в onCloseRequest (Alt+F4), где Compose-scope ещё не доступен.
        val windowHolder = remember { java.util.concurrent.atomic.AtomicReference<java.awt.Window?>(null) }
        fun closeImmediately() {
            // Кнопка закрытия должна срабатывать сразу: прячем окно, потом разбираем
            // ресурсы (освобождение D3D-хоста не мгновенное).
            runCatching { windowHolder.get()?.isVisible = false }
            exitApplication()
        }
        Window(
            onCloseRequest = { closeImmediately() },
            title = if (triangle) "D3D11 triangle preview" else "VibeToon Windows renderer preview",
            state = state,
            undecorated = !triangle,
            icon = painterResource("icons/vibetoon_icon.png"),
            onPreviewKeyEvent = { event -> handleKey(event) },
        ) {
            val awtWindow = window
            windowHolder.set(awtWindow)
            // Колесо живёт в постоянном лёгком AWT-окне: создавать прозрачное окно прямо
            // в обработчике правой кнопки — это и был «зависший» редактор.
            var pieOverlay by remember { mutableStateOf<PieMenuOverlay?>(null) }
            DisposableEffect(awtWindow, pieMenu) {
                val overlay = PieMenuOverlay(pieMenu, awtWindow)
                pieMenu.onChanged = { overlay.refresh() }
                pieOverlay = overlay
                onDispose {
                    if (pieMenu.onChanged != null) pieMenu.onChanged = null
                    overlay.dispose()
                    pieOverlay = null
                    pieRotateTimer.stop()
                }
            }
            // Минимальный размер окна: интерфейс ломается (обрезанный текст, слипшиеся кнопки),
            // если тянуть окно до нуля.
            DisposableEffect(awtWindow) {
                // В smoke-прогонах окно специально маленькое: минимум мешал бы проверкам ресайза.
                if (!smoke) awtWindow.minimumSize = java.awt.Dimension(1180, 720)
                // Подложка окна: Windows закрашивает ею открывшийся при ресайзе край раньше,
                // чем Compose/D3D нарисуют кадр. Светлый дефолт AWT давал белую полосу справа.
                awtWindow.background = StudioWindowTheme.awtWindowErase()
                onDispose { }
            }
            // Первое открытие меню платило за создание слоя попапа и раскладку текста.
            // Прогрев — пустой попап за пределами экрана на старте (в smoke пропускается).
            StudioPopupWarmup(smoke = smoke, triangle = triangle)
            // Потеря фокуса окна: закрываем все меню-попапы. Иначе они остаются висеть
            // поверх других приложений (попапы живут отдельными окнами слоя WINDOW).
            DisposableEffect(awtWindow) {
                val listener = object : java.awt.event.WindowAdapter() {
                    override fun windowDeactivated(e: java.awt.event.WindowEvent) {
                        StudioPopups.dismissAll()
                        showShortcuts = false
                        hotkeyCapture = null
                        newProjectOpen = false
                        showAbout = false
                        if (textFocus.clear()) VtLog.i("keys", "ввод сброшен: окно потеряло фокус")
                        // Зажатое перо при переключении окна: отпускание не придёт, поэтому
                        // штрих завершается самим (паттерн Krita lostFocusEvent).
                        previewRef.get()?.finishActiveStrokeOnFocusLoss()
                        pieMenu.hide()
                        pieOverlay?.hide()
                        pieRotateTimer.stop()
                        pieOpen = false
                    }
                }
                awtWindow.addWindowFocusListener(listener)
                onDispose { awtWindow.removeWindowFocusListener(listener) }
            }
            val latestAwtKeyHandler by rememberUpdatedState<(java.awt.event.KeyEvent) -> Boolean>(::handleAwtKey)
            // Одно нажатие может прийти по нескольким путям (диспетчер, пост-процессор,
            // глобальный слушатель). Дедуп по метке времени события: одно нажатие = одно действие.
            val lastKeyStamp = remember { java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE) }
            val handleShortcutOnce: (java.awt.event.KeyEvent) -> Boolean = { event ->
                val stamp = event.`when` * 4096L + (event.keyCode and 0xFFF)
                if (event.`when` != 0L && lastKeyStamp.getAndSet(stamp) == stamp) {
                    true
                } else {
                    latestAwtKeyHandler(event)
                }
            }
            DisposableEffect(awtWindow, preview) {
                val focusManager = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
                // Наше окно — это само Compose-окно ИЛИ любое окно, которое им порождено
                // (compose.layers.type=WINDOW рисует попапы/слои отдельными JWindow; раньше
                // такие окна считались «чужими» и все AWT-горячие клавиши молча пропадали).
                fun isOwnWindow(window: java.awt.Window?): Boolean {
                    var w: java.awt.Window? = window
                    while (w != null) {
                        if (w === awtWindow) return true
                        w = (w as? java.awt.Dialog)?.owner ?: (w as? java.awt.Window)?.owner
                    }
                    if (window == null) return true
                    // Попапы/слои Compose (compose.layers.type=WINDOW) бывают без владельца.
                    // Это всё равно наши окна, и они не должны глотать глобальные горячие
                    // клавиши — именно из-за них Ctrl+Z «пропадал» после работы с меню.
                    return window !is java.awt.Dialog && window !is java.awt.Frame
                }
                val dispatcher = java.awt.KeyEventDispatcher { event ->
                    if (event.id != java.awt.event.KeyEvent.KEY_PRESSED) return@KeyEventDispatcher false
                    val source = event.component
                    val owner = if (source != null) SwingUtilities.getWindowAncestor(source) else awtWindow
                    // Диалоги (системный IFileDialog или Swing-фолбэк) — чужие окна: их клавиши не трогаем.
                    if (!isOwnWindow(owner)) {
                        if (event.isControlDown && (event.keyCode == java.awt.event.KeyEvent.VK_Z ||
                                event.keyCode == java.awt.event.KeyEvent.VK_Y)) {
                            VtLog.w("keys", "Ctrl+Z/Y не обработан: окно ${owner?.javaClass?.name ?: "null"} не наше")
                        }
                        return@KeyEventDispatcher false
                    }
                    handleShortcutOnce(event)
                }
                // Второй путь на случай, если событие уже кем-то израсходовано
                // (Skiko/Compose забирает клавиши себе, и диспетчер до них не доходит).
                val postProcessor = java.awt.KeyEventPostProcessor { event ->
                    if (event.id != java.awt.event.KeyEvent.KEY_PRESSED || !event.isControlDown) return@KeyEventPostProcessor false
                    val owner = event.component?.let { SwingUtilities.getWindowAncestor(it) }
                    if (owner != null && !isOwnWindow(owner)) return@KeyEventPostProcessor false
                    handleShortcutOnce(event)
                }
                // Третий путь: глобальный слушатель AWT видит нажатие даже если фокус уехал
                // в чужое окно (после меню/дропдауна это и убивало Ctrl+Z).
                val toolkit = java.awt.Toolkit.getDefaultToolkit()
                val globalKey = java.awt.event.AWTEventListener { raw ->
                    val key = raw as? java.awt.event.KeyEvent ?: return@AWTEventListener
                    if (key.id != java.awt.event.KeyEvent.KEY_PRESSED || !key.isControlDown) return@AWTEventListener
                    val keyOwner = key.component?.let { SwingUtilities.getWindowAncestor(it) }
                    if (keyOwner != null && !isOwnWindow(keyOwner)) return@AWTEventListener
                    handleShortcutOnce(key)
                }
                runCatching { toolkit.addAWTEventListener(globalKey, java.awt.AWTEvent.KEY_EVENT_MASK) }
                    .onFailure { VtLog.w("keys", "глобальный слушатель клавиш недоступен: ${it.message}") }
                focusManager.addKeyEventDispatcher(dispatcher)
                focusManager.addKeyEventPostProcessor(postProcessor)
                onDispose {
                    focusManager.removeKeyEventDispatcher(dispatcher)
                    focusManager.removeKeyEventPostProcessor(postProcessor)
                    runCatching { toolkit.removeAWTEventListener(globalKey) }
                }
            }
            DisposableEffect(preview) {
                preview?.onStrokeHistoryChanged = { undo, redo ->
                    strokeUndo = undo; strokeRedo = redo
                    // Маршрутизатору Ctrl+Z нужна доступность истории штрихов и до состава UI.
                    strokeHistoryFlags[0] = if (undo) 1 else 0
                    strokeHistoryFlags[1] = if (redo) 1 else 0
                }
                preview?.onActionRejected = { reason -> metadataMessage = reason }
                // Клик по холсту = конец ввода: без этого «залипший» флаг текстового поля
                // глушил Space до конца сессии (sprint 25).
                preview?.onCanvasPressed = {
                    if (textFocus.clear()) VtLog.i("keys", "ввод сброшен: клик по холсту")
                }
                // Пирог-меню по правой кнопке: окно живёт в AWT, холст только сообщает позицию.
                val pie = pieMenu
                preview?.pieMenuHost = object : RendererPreview.PieMenuHost {
                    override fun pieShow(screenX: Int, screenY: Int) {
                        pie.showAt(screenX, screenY)
                        pieOverlay?.show(screenX, screenY)
                        if (!pieRotateTimer.isRunning) pieRotateTimer.start()
                        pieOpen = true
                    }
                    override fun pieMove(screenX: Int, screenY: Int) {
                        // Перерисовку окна делает onChanged контроллера (Swing сам склеивает
                        // несколько repaint в один), камера — таймер вращения.
                        pie.pointerMoved(screenX, screenY)
                    }
                    override fun pieCommit(screenX: Int, screenY: Int) {
                        pie.commit(screenX, screenY)
                        pieOverlay?.hide()
                        val milli = pieRotationMilli.getAndSet(0)
                        if (milli != 0) previewRef.get()?.rotateCameraBy(milli / 1000f)
                        pieRotateTimer.stop()
                        pieOpen = false
                    }
                    override fun pieCancel() {
                        pie.hide()
                        pieOverlay?.hide()
                        pieRotateTimer.stop()
                        pieOpen = false
                    }
                }
                onDispose {
                    preview?.pieMenuHost = null
                    pie.hide()
                    pieOverlay?.hide()
                    pieRotateTimer.stop()
                    pieOpen = false
                }
                preview?.onTimelineChanged = { snap -> timelineSnap = snap }
                preview?.onLayersChanged = {
                    layerPanel = it
                    if (!it.selecting) {
                        documentLoading = false
                        isolatedLayerTab = preview.isolateSelectedLayer
                    }
                    panelRevision++
                    toolHistory.sync(preview.currentDocumentId, it, tool)
                    historyVersion++
                }
                preview?.onColorPicked = { argb ->
                    // A grey/black sample carries no hue; keep the hue the user already picked.
                    color = StudioColor.fromArgb(argb, color.hue)
                    recentColors = (listOf(argb) + recentColors).distinct().take(10)
                }
                preview?.onCameraChanged = { next -> camera = next }
                preview?.let {
                    layerPanel = it.latestLayerPanel
                    timelineSnap = it.latestTimelineSnapshot
                    toolHistory.sync(it.currentDocumentId, layerPanel, tool)
                    historyVersion++
                    it.setStudioTool(studioTool)
                    it.setBrushDiameter(brushDiameter)
                    it.setPaintStyle(color, strokeOpacity, alphaLock)
                }
                onDispose {
                    toolHistory.clear()
                    preview?.onStrokeHistoryChanged = null
                    preview?.onTimelineChanged = null
                    preview?.onLayersChanged = null
                    preview?.onColorPicked = null
                    preview?.onCameraChanged = null
                    preview?.let { SwingUtilities.invokeLater { it.close() } }
                }
            }
            // Brush colour / size / opacity reach the stroke pipeline on the next paintBegin.
            LaunchedEffect(color, strokeOpacity, alphaLock) {
                preview?.setPaintStyle(color, strokeOpacity, alphaLock)
            }
            LaunchedEffect(brushDiameter) { preview?.setBrushDiameter(brushDiameter) }
            LaunchedEffect(brushHardness) { preview?.setBrushHardness(brushHardness) }
            LaunchedEffect(smudgeSettings) { preview?.setSmudgeParams(smudgeSettings) }
            // Onion skin is a display overlay of the neighbouring frames; toggling it never edits pixels.
            LaunchedEffect(onionSkin, onionSettings) {
                // Включённость хранится отдельным тумблером/меню, остальные параметры — в onionSettings.
                preview?.setOnionSettings(onionSettings.copy(enabled = onionSkin))
            }
            LaunchedEffect(playResolution) { preview?.setPlayResolution(playResolution) }
            LaunchedEffect(studioTool) { preview?.setStudioTool(studioTool) }
            LaunchedEffect(stabilizerEnabled, smoothingAmount) {
                preview?.setStabilizer(stabilizerEnabled, smoothingAmount)
            }
            LaunchedEffect(strokeInterpolation, taperSpec) {
                // Смоук-режимы сверяют пиксели кадра: движок штриха там остаётся нейтральным.
                if (smoke || triangle) return@LaunchedEffect
                preview?.setStrokeInterpolation(strokeInterpolation)
                preview?.setStrokeTaper(taperSpec)
            }
            LaunchedEffect(preview, smoke) {
                if (smoke || triangle) {
                    startupReady = true
                    return@LaunchedEffect
                }
                if (showStart) {
                    // Стартовый экран — это Compose-интерфейс, ему кадр GPU не нужен. Раньше
                    // здесь ждали первый кадр, а при задержке шейдеров человек смотрел на
                    // заставку поверх стартового экрана все 4 секунды.
                    startupReady = true
                    return@LaunchedEffect
                }
                var waited = 0L
                while (true) {
                    val p = preview
                    val librariesLoaded = startup != null
                    val previewCreated = p != null
                    val frames = p?.framesCompleted ?: 0
                    val stage = startupStageLabel(librariesLoaded, previewCreated, p?.lastError, frames)
                    val progress = startupStageProgress(librariesLoaded, previewCreated, frames)
                    if (progress != warmupProgress) warmupProgress = progress
                    // Композиция обновляется только при СМЕНЕ этапа. Раньше строка писалась
                    // каждые 60 мс, и всё окно перерисовывалось 16 раз в секунду; во время
                    // перетаскивания окна это упиралось в Skiko-Present на EDT («EDT занят
                    // >1.5 c»). Теперь за весь прогрев — единицы перерисовок.
                    if (stage != warmupStage) warmupStage = stage
                    if (p != null && p.framesCompleted > 0) break
                    if (p != null && p.lastError != null) {
                        delay(800)
                        break
                    }
                    waited += WARMUP_POLL_MILLIS
                    if (waited == 2_000L) {
                        VtLog.w("startup", "2 c без первого кадра (сцена: $warmupStage)")
                    }
                    if (waited > 4_000L) {
                        // Держать человека на заставке нельзя: интерфейс показываем, а первый
                        // кадр догревается в фоне (в шапке виден статус «Starting renderer…»).
                        VtLog.w("startup", "4 c без первого кадра (сцена: $warmupStage) — показываем интерфейс")
                        break
                    }
                    delay(WARMUP_POLL_MILLIS)
                }
                startupReady = true
            }
            // Пока стартовый экран закрывает холст, превью не рисует и не презентует кадры:
            // ровно тот же контур, что в открытом проекте (там кадры идут только по запросу
            // видимого холста). Первый кадр заказывается в момент скрытия стартового экрана.
            LaunchedEffect(preview, showStart) {
                preview?.setStartScreenCovered(showStart)
            }
            LaunchedEffect(preview, showStart) {
                val p = preview
                waitingForFirstFrame = p != null && !showStart && p.framesCompleted == 0 && p.lastError == null
                if (waitingForFirstFrame && p != null) {
                    while (p.framesCompleted == 0 && p.lastError == null) delay(40)
                    waitingForFirstFrame = false
                }
            }
            // A project requested from the Start Screen needs a live renderer host first.
            LaunchedEffect(preview, pendingProject, pendingPsdOpen, pendingProjectFile) {
                val p = preview ?: return@LaunchedEffect
                val project = pendingProject
                val psd = pendingPsdOpen
                val projectFile = pendingProjectFile
                if (project == null && psd == null && projectFile == null) return@LaunchedEffect
                // Ждём именно готовности нативного хоста, а не первого кадра: если кадр по
                // какой-то причине не пришёл, документ всё равно должен открыться (раньше
                // «PSD не грузится» означало ровно это ожидание).
                var attempts = 0
                while (attempts < 600 && !p.hostReady && p.lastError == null) {
                    delay(50)
                    attempts++
                }
                // Ярлыки названы честно. `framesCompleted` — МОНОТОННЫЙ счётчик кадров,
                // которые хост отрисовал с момента создания (отсюда «frames=15519» в отчёте:
                // это не кадры таймлайна, а накопленные кадры рендерера). Кадры таймлайна и
                // реальный размер холста печатаются отдельными полями — раньше строка
                // смешивала их, и просадка холста до превью-размера читалась как аномалия.
                val timelineFrames = p.latestTimelineSnapshot?.frameCount ?: 0
                val canvas = p.canvasSize()
                val canvasText = canvas?.let { "${it.first}x${it.second}" } ?: "нет"
                VtLog.i(
                    "open",
                    "открытие документа: hostReady=${p.hostReady} кадров-нарисовано=${p.framesCompleted} " +
                        "кадров-таймлайна=$timelineFrames холст=$canvasText " +
                        "error=${p.lastError} project=${project != null} psd=$psd ожидание=${attempts * 50} ms",
                )
                // Явный след смены холста: «128x128» — размер превью-хоста до загрузки документа,
                // а не уменьшение рисунка. Видно и загрузку настоящего документа.
                VtLog.i("canvas", "перед открытием: холст=$canvasText кадров-таймлайна=$timelineFrames")
                if (p.hostReady && p.lastError == null) {
                    documentLoading = true
                    if (project != null) {
                        if (!p.newStarterDocument(project.width, project.height)) {
                            documentLoading = false
                            metadataMessage = "New project could not start: renderer is busy"
                        } else {
                            // Sprint 29-fix: ключи, история и выделение старого проекта не должны
                            // применяться к новому — иначе новый холст стартовал «сжатым» и с
                            // чужими трансформами (баг после включения Transform/Mesh/Warp).
                            timelineSettings = TimelineSettings()
                            editPayloads = EditPayloads.EMPTY
                            editHistory.clear()
                            selection = Selection.NONE
                            // Спринт 31: эффекты и символы старого проекта тоже не наследуются.
                            fxStack = emptyList()
                            symbols = emptyList()
                            selectedSymbolId = null
                            VtLog.i(
                                "timeline",
                                "новый проект: ключи и история правок сброшены (mode=${timelineSettings.mode.name})",
                            )
                        }
                    } else if (projectFile != null) {
                        if (!p.openProjectDocument(projectFile)) {
                            documentLoading = false
                            metadataMessage = "Проект не открыт: ${p.openDocumentRejection ?: "неизвестная причина"}"
                        } else {
                            // Sprint 26: sidecar настроек таймлайна рядом с проектом. Файла может
                            // не быть (старый проект) — тогда остаются значения по умолчанию.
                            val sidecar = TimelineSettingsStore.readFile(java.nio.file.Path.of(projectFile))
                            fxStack = sidecar.fx
                            symbols = sidecar.symbols
                            selectedSymbolId = sidecar.symbols.firstOrNull()?.id
                            VtLog.i("fx", "из проекта: эффектов ${fxStack.size}, символов ${symbols.size}")
                            timelineSettings = sidecar.settings
                            editPayloads = sidecar.payloads
                            editHistory.clear()
                            VtLog.i(
                                "timeline",
                                "настройки открыты: режим=${timelineSettings.mode.name}, " +
                                    "промежутки=${timelineSettings.gapFill.name}, ключей=${timelineSettings.sortedKeys.size}",
                            )
                        }
                    } else if (psd != null) {
                        if (!p.openPsdDocument(psd)) {
                            documentLoading = false
                            metadataMessage = "PSD не открыт: ${p.openDocumentRejection ?: "неизвестная причина"}"
                            VtLog.w("open", "PSD отклонён: ${p.openDocumentRejection}")
                        } else {
                            VtLog.i("open", "PSD отправлен в рабочий поток: $psd")
                        }
                    }
                    if (!p.latestLayerPanel.selecting) documentLoading = false
                } else {
                    metadataMessage = p.lastError ?: "Renderer did not become ready"
                    VtLog.e("open", "рендерер не готов: hostReady=${p.hostReady} error=${p.lastError}")
                }
                pendingProject = null
                pendingPsdOpen = null
                pendingProjectFile = null
            }
            // Страховка: если загрузка документа не завершилась за 30 с, баннер «Loading project…»
            // не должен висеть вечно — показываем причину и снимаем блокировку.
            LaunchedEffect(documentLoading) {
                if (!documentLoading) return@LaunchedEffect
                delay(30_000)
                if (documentLoading) {
                    documentLoading = false
                    metadataMessage = "Документ не открылся за 30 с: " +
                        (preview?.lastError ?: "нет ответа рендерера")
                }
            }
            // Размер холста меняется при открытии/новом проекте. Логируем только реальные
            // изменения: строка «128x128» в отчёте была размером превью-хоста, а не холста.
            LaunchedEffect(layerPanel.loaded, canvasGeometry) {
                val size = canvasGeometry ?: return@LaunchedEffect
                VtLog.i(
                    "canvas",
                    "холст=${size.first}x${size.second} документ=${layerPanel.loaded} " +
                        "слоёв=${layerPanel.layers.size}",
                )
            }
            // Record the document geometry in the recent list once the session is actually loaded.
            LaunchedEffect(layerPanel, pendingRecentPath) {
                val path = pendingRecentPath ?: return@LaunchedEffect
                if (!layerPanel.loaded) return@LaunchedEffect
                val size = preview?.canvasSize() ?: return@LaunchedEffect
                val title = pendingRecentTitle ?: Path.of(path).fileName.toString()
                // Эскиз считаем по модели на рабочем потоке: карточка в списке недавних
                // должна показывать сам кадр, а не прочерк.
                // Сводка открытия: сколько слоёв реально декодировано (часть может не влезть
                // в бюджет памяти — это видно в статус-строке, а не «пустой холст без причин»).
                metadataMessage = preview?.lastOpenSummary ?: metadataMessage
                preview?.captureThumbnail { thumb ->
                    recentProjects = runCatching {
                        RecentProjectsStore.record(path, title, size.first, size.second, thumb)
                    }.getOrDefault(recentProjects)
                }
                pendingRecentPath = null
                pendingRecentTitle = null
            }

            MaterialTheme(colors = StudioTheme.colors) {
                Box(Modifier.fillMaxSize()) {
                    val hasSession = preview?.isInteractiveSession == true
                    val interactiveReady = preview != null && hasSession && !metadataBusy && !timelinePlaying &&
                        !layerPanel.unavailable && !layerPanel.selecting
                    val canvasSize = preview?.canvasSize()
                    val documentLabel =
                        preview?.activePsdPath?.let { runCatching { Path.of(it).fileName.toString() }.getOrNull() }
                            ?: if (showStart) "VibeToon Studio" else projectName
                    val geometryText = canvasSize?.let { "${it.first} × ${it.second}" } ?: "No document"
                    val menus = listOf(
                        StudioMenu(
                            "File",
                            listOf(
                                StudioMenuEntry("New Project…", "Ctrl+N") { newProjectOpen = true },
                                StudioMenuEntry("Open Project…", "", interactiveReady) { chooseProjectOpen() },
                                StudioMenuEntry("Open PSD…", "Ctrl+O", preview != null) { choosePsd() },
                                StudioMenuEntry("Save Project", "Ctrl+S", interactiveReady) { saveProjectQuick() },
                                StudioMenuEntry("Save Project As…", "Ctrl+Shift+S", interactiveReady) { saveProjectAs() },
                                StudioMenuEntry("Save Tool Metadata…", "", interactiveReady) { saveMetadata() },
                                StudioMenuEntry("Load Tool Metadata…", "", interactiveReady) { loadMetadata() },
                                null,
                                StudioMenuEntry("Export…", "", interactiveReady) {
                                    exportRange = null
                                    showExportDialog = true
                                },
                                StudioMenuEntry("Export PNG…", "", interactiveReady) { exportSession(ExportFormat.PNG) },
                                StudioMenuEntry("Export ZIP…", "", interactiveReady) { exportSession(ExportFormat.ZIP) },
                                StudioMenuEntry("Export GIF…", "", interactiveReady) { exportSession(ExportFormat.GIF) },
                                StudioMenuEntry("Export MOV…", "", interactiveReady) { exportSession(ExportFormat.MOV) },
                                null,
                                StudioMenuEntry("Close Document", "", interactiveReady) {
                                    setTimelinePlayback(false)
                                    showStart = !smoke
                                },
                                StudioMenuEntry("Exit", "Alt+F4") { exitApplication() },
                            ),
                        ),
                        StudioMenu(
                            "Edit",
                            listOf(
                                // Sprint 28: меню идут тем же путём, что и Ctrl+Z, иначе пункт
                                // «Undo» отменял штрих, даже когда последней была правка рамки.
                                StudioMenuEntry("Undo", "Ctrl+Z", interactiveReady && (strokeUndo || editHistory.canUndo)) {
                                    runAction(ActionId.UNDO)
                                },
                                StudioMenuEntry("Redo", "Ctrl+Shift+Z / Ctrl+Y", interactiveReady && (strokeRedo || editHistory.canRedo)) {
                                    runAction(ActionId.REDO)
                                },
                                null,
                                StudioMenuEntry("Undo Tool", "", interactiveReady) {
                                    if (currentSessionReady()) toolHistory.undo()?.let { tool = it; preview?.setTool(it) }
                                    historyVersion++
                                },
                                StudioMenuEntry("Redo Tool", "", interactiveReady) {
                                    if (currentSessionReady()) toolHistory.redo()?.let { tool = it; preview?.setTool(it) }
                                    historyVersion++
                                },
                            ),
                        ),
                        StudioMenu(
                            "Frame",
                            listOf(
                                StudioMenuEntry("Selection (rect)", "", interactiveReady) {
                                    editTool = if (editTool == EditTool.SELECT_RECT) null else EditTool.SELECT_RECT
                                },
                                StudioMenuEntry("Selection (lasso)", "", interactiveReady) {
                                    editTool = if (editTool == EditTool.SELECT_LASSO) null else EditTool.SELECT_LASSO
                                },
                                null,
                                StudioMenuEntry("Move", "", interactiveReady) {
                                    editTool = if (editTool == EditTool.MOVE) null else EditTool.MOVE
                                },
                                StudioMenuEntry("Scale", "", interactiveReady) {
                                    editTool = if (editTool == EditTool.SCALE) null else EditTool.SCALE
                                },
                                StudioMenuEntry("Rotate", "", interactiveReady) {
                                    editTool = if (editTool == EditTool.ROTATE) null else EditTool.ROTATE
                                },
                                null,
                                StudioMenuEntry("Mesh", "", interactiveReady) {
                                    editTool = if (editTool == EditTool.MESH) null else EditTool.MESH
                                },
                                StudioMenuEntry("Warp", "", interactiveReady) {
                                    editTool = if (editTool == EditTool.WARP) null else EditTool.WARP
                                },
                                null,
                                StudioMenuEntry("Clear Selection", "", interactiveReady && selection.isActive) {
                                    selection = Selection.NONE
                                },
                            ),
                        ),
                        StudioMenu(
                            "View",
                            listOf(
                                StudioMenuEntry("Zoom In", "+", preview != null) { preview?.zoomBy(1.25f) },
                                StudioMenuEntry("Zoom Out", "-", preview != null) { preview?.zoomBy(1f / 1.25f) },
                                StudioMenuEntry("Reset View", "Ctrl+0", preview != null) { preview?.resetCamera() },
                                null,
                                StudioMenuEntry("Rotate 90°", "", preview != null) { preview?.rotateCameraBy(90f) },
                                StudioMenuEntry("Flip Horizontal", "", preview != null) {
                                    preview?.setCameraFlip(!camera.flipX, camera.flipY)
                                },
                                StudioMenuEntry("Flip Vertical", "", preview != null) {
                                    preview?.setCameraFlip(camera.flipX, !camera.flipY)
                                },
                                null,
                                StudioMenuEntry("Onion Skin", "", interactiveReady) { onionSkin = !onionSkin },
                                null,
                                // Быстрые пресеты кальки: тот же D3D11-контур, меняются только
                                // параметры отображения. Включённость кальки не трогаем.
                                *ONION_PRESETS.map { preset ->
                                    StudioMenuEntry(
                                        "Onion ${preset.label} · ${preset.hint}",
                                        "",
                                        interactiveReady,
                                    ) {
                                        onionSettings = onionSettings.applyPreset(preset)
                                    }
                                }.toTypedArray(),
                            ),
                        ),
                        StudioMenu(
                            "Layer",
                            listOf(
                                StudioMenuEntry(
                                    "Select Layer Below", "",
                                    panelNavigationTarget(hasSession, layerPanel, -1) != null,
                                ) { panelNavigationTarget(hasSession, layerPanel, -1)?.let { preview?.selectLayer(it) } },
                                StudioMenuEntry(
                                    "Select Layer Above", "",
                                    panelNavigationTarget(hasSession, layerPanel, 1) != null,
                                ) { panelNavigationTarget(hasSession, layerPanel, 1)?.let { preview?.selectLayer(it) } },
                                null,
                                StudioMenuEntry("Move Layer Up", "", interactiveReady) {
                                    selectedLayerRecord(layerPanel)?.index?.let { preview?.reorderLayer(it, 1) }
                                },
                                StudioMenuEntry("Move Layer Down", "", interactiveReady) {
                                    selectedLayerRecord(layerPanel)?.index?.let { preview?.reorderLayer(it, -1) }
                                },
                                null,
                                StudioMenuEntry("Toggle Visibility", "", interactiveReady) {
                                    selectedLayerRecord(layerPanel)?.index?.let { preview?.toggleLayerVisibility(it) }
                                },
                                null,
                                StudioMenuEntry("Add Layer", "", interactiveReady) { preview?.addLayer() },
                                StudioMenuEntry("Add Group", "", interactiveReady) { preview?.addGroup() },
                                StudioMenuEntry("Group Selection", "", interactiveReady) { preview?.groupSelectedLayer() },
                                StudioMenuEntry("Delete Layer", "", interactiveReady && layerPanel.layers.size > 1) {
                                    preview?.deleteSelectedLayer()
                                },
                            ),
                        ),
                        StudioMenu(
                            "Animation",
                            listOf(
                                StudioMenuEntry("Previous Frame", "Left", interactiveReady) { stepFrame(-1) },
                                StudioMenuEntry("Next Frame", "Right", interactiveReady) { stepFrame(1) },
                                null,
                                StudioMenuEntry("New Frame", "", interactiveReady) {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.ADD_BLANK)
                                },
                                StudioMenuEntry("Duplicate Frame", "", interactiveReady) {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.DUPLICATE)
                                },
                                StudioMenuEntry("Delete Frame", "", interactiveReady) {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.DELETE)
                                },
                                null,
                                StudioMenuEntry("New Drawing (cel)", "", interactiveReady) { preview?.addCelForSelectedLayer() },
                                StudioMenuEntry("Duplicate Cel", "", interactiveReady) { preview?.duplicateCelForSelectedLayer() },
                                StudioMenuEntry("Extend Exposure", "", interactiveReady) { preview?.extendCelForSelectedLayer() },
                                StudioMenuEntry("Delete Cel", "", interactiveReady) { preview?.deleteCelForSelectedLayer() },
                                null,
                                StudioMenuEntry("Play / Pause", "Space", timelinePlaying || interactiveReady) { toggleTimelinePlay() },
                                StudioMenuEntry("Loop Playback", "", interactiveReady) { loopPlayback = !loopPlayback },
                                StudioMenuEntry("Timeline Undo", "", interactiveReady) {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.UNDO)
                                },
                                StudioMenuEntry("Timeline Redo", "", interactiveReady) {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.REDO)
                                },
                            ),
                        ),
                        StudioMenu(
                            "Help",
                            listOf(
                                StudioMenuEntry("Settings…", "Ctrl+,") { showSettings = true },
                                StudioMenuEntry("Keyboard Shortcuts", "F1") { showShortcuts = true },
                                StudioMenuEntry("About VibeToon", "") { showAbout = true },
                            ),
                        ),
                    )
                    Column(Modifier.fillMaxSize().background(StudioPalette.Window)) {
                        StudioTitleBar(
                            window = awtWindow,
                            documentLabel = documentLabel,
                            subtitle = if (showStart) "" else geometryText,
                            startScreen = showStart,
                            onClose = { closeImmediately() },
                        )
                        StudioMenuBar(menus)
                        StudioHairline()
                        val loadingLabel = when {
                            startup == null -> "Starting VibeToon…"
                            documentLoading || pendingPsdOpen != null || pendingProject != null -> "Loading project…"
                            waitingForFirstFrame -> if (initialPsdPath == null) "Starting renderer…" else "Loading project…"
                            else -> null
                        }
                        if (loadingLabel != null) {
                            Row(
                                Modifier.fillMaxWidth().background(StudioPalette.PanelRaised)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Image(painterResource("icons/vibetoon_icon.png"), null, Modifier.width(20.dp).height(20.dp))
                                androidx.compose.material.CircularProgressIndicator(Modifier.width(16.dp).height(16.dp), strokeWidth = 2.dp)
                                Text(loadingLabel, color = StudioPalette.Text, fontSize = 12.sp)
                            }
                        } else if (showStart && startup?.isFailure == true) {
                            StudioCaption("Native startup failed: ${startup?.exceptionOrNull()?.message}", Modifier.padding(8.dp))
                        }
                        if (showStart) {
                            StartScreen(
                                recent = recentProjects,
                                enabled = preview != null,
                                // Пока окно тянут, карточки не декодируют эскизы (см. спринт 33).
                                dragPaused = windowDragging,
                                onNewProject = { newProjectOpen = true },
                                onOpenImage = { choosePsd() },
                                onOpenProject = { chooseProjectOpen() },
                                onOpenRecent = { openRecent(it) },
                                onClearRecent = {
                                    recentProjects = runCatching { RecentProjectsStore.clear() }
                                        .getOrDefault(emptyList<RecentProjectEntry>())
                                },
                            )
                        } else {
                            Row(
                                Modifier.fillMaxWidth().height(StudioOptionsHeight).background(StudioPalette.Panel)
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // Верхняя строка — только быстрые настройки кисти и отмена.
                                // New/Open/Save живут в меню File, инструменты — в левом доке:
                                // дублирующих кнопок быть не должно.
                                // Undo/Redo — заметно крупнее остальных: это самые частые кнопки.
                                // Sprint 28: кнопки идут тем же маршрутом, что Ctrl+Z и меню.
                                StudioChip(
                                    "\u21B6 Undo",
                                    false,
                                    interactiveReady && (strokeUndo || editHistory.canUndo),
                                    emphasis = true,
                                ) { runAction(ActionId.UNDO) }
                                StudioChip(
                                    "Redo \u21B7",
                                    false,
                                    interactiveReady && (strokeRedo || editHistory.canRedo),
                                    emphasis = true,
                                ) { runAction(ActionId.REDO) }
                                StudioChip("Save", false, interactiveReady) { saveProjectQuick() }
                                Spacer(Modifier.width(10.dp))
                                // Быстрые пресеты: данные готовятся здесь, меню только рисует.
                                // Отдельной полосы над холстом больше нет (sprint 24).
                                val quickPresets = BrushQuickPresets.all(labPresets)
                                val quickSelection = quickPresetId?.let { id -> quickPresets.firstOrNull { it.id == id } }
                                val quickCurrent = remember(
                                    labRevision, brushDiameter, strokeOpacity, brushHardness, stabilizerEnabled,
                                    smoothingAmount, strokeInterpolation, taperSpec, studioTool,
                                ) {
                                    BrushPreset(
                                        name = brushLab.current.name,
                                        tool = studioTool,
                                        diameter = brushDiameter,
                                        opacity = strokeOpacity,
                                        hardness = brushHardness,
                                        spacing = brushLab.current.spacing,
                                        stabilizer = stabilizerEnabled,
                                        stabilizerStrength = smoothingAmount,
                                        interpolation = strokeInterpolation,
                                        taper = taperSpec,
                                        pressureSize = brushLab.current.pressureSize,
                                        pressureOpacity = brushLab.current.pressureOpacity,
                                    )
                                }
                                val quickModified = quickSelection
                                    ?.let { quick -> BrushQuickPresets.differences(quick, quickCurrent, smudgeSettings) }
                                    .orEmpty()
                                val applyQuickPreset: (BrushQuickPreset) -> Unit = { quick ->
                                    if (brushLab.replace(quick.preset)) labRevision++
                                    applyPreset(quick.preset)
                                    quick.smudge?.let { smudgeSettings = it.sanitized() }
                                    quickPresetId = quick.id
                                    labStatus = "Пресет: ${quick.label}"
                                }
                                StudioBrushMenu(
                                    currentName = labPresets.firstOrNull { it.name == brushLab.current.name }?.name
                                        ?: brushLab.current.name,
                                    presets = labPresets,
                                    current = brushLab.current,
                                    enabled = interactiveReady,
                                    onPick = { preset ->
                                        brushLab.replace(preset)
                                        labRevision++
                                        applyPreset(preset)
                                        labStatus = "Пресет: ${preset.name}"
                                    },
                                    onOpenLab = { brushLabOpen = true },
                                    quickPresets = quickPresets,
                                    selectedQuickId = quickPresetId,
                                    quickModified = quickModified,
                                    onPickQuick = applyQuickPreset,
                                    onRevertQuick = {
                                        quickPresets.firstOrNull { it.id == quickPresetId }?.let(applyQuickPreset)
                                    },
                                )
                                StudioSliderBar(
                                    "Opacity",
                                    "${(strokeOpacity * 100f).toInt()}%",
                                    strokeOpacity,
                                    interactiveReady,
                                    { strokeOpacity = it.coerceIn(0.01f, 1f) },
                                    modifier = Modifier.width(188.dp),
                                    number = StudioSliderNumber(0f..100f, strokeOpacity * 100f, "%", 0) {
                                        strokeOpacity = (it / 100f).coerceIn(0.01f, 1f)
                                    },
                                )
                                StudioSliderBar(
                                    "Size",
                                    "${brushDiameter.toInt()} px",
                                    (brushDiameter - MIN_BRUSH_DIAMETER) / (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER),
                                    interactiveReady,
                                    {
                                        brushDiameter = (MIN_BRUSH_DIAMETER + it * (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER))
                                            .coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)
                                    },
                                    modifier = Modifier.width(188.dp),
                                    number = StudioSliderNumber(MIN_BRUSH_DIAMETER..MAX_BRUSH_DIAMETER, brushDiameter, " px", 0) {
                                        brushDiameter = it.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)
                                    },
                                )
                                Spacer(Modifier.weight(1f))
                            }
                            // Полоса быстрых пресетов убрана: пресеты живут в меню Brush (sprint 24).
                            Row(Modifier.weight(1f).fillMaxWidth()) {
                                StudioToolBox(
                                    modifier = Modifier.width(leftDockWidth.coerceIn(220.dp, 420.dp)),
                                    tool = studioTool,
                                    enabled = interactiveReady,
                                    color = color,
                                    recentColors = recentColors,
                                    brushDiameter = brushDiameter,
                                    opacity = strokeOpacity,
                                    alphaLock = alphaLock,
                                    stabilizer = stabilizerEnabled,
                                    smoothing = smoothingAmount,
                                    onTool = ::selectTool,
                                    onColor = { color = it },
                                    onBrushDiameter = { brushDiameter = it },
                                    onOpacity = { strokeOpacity = it.coerceIn(0.01f, 1f) },
                                    onAlphaLock = { alphaLock = it },
                                    onStabilizer = { stabilizerEnabled = it },
                                    onSmoothing = { smoothingAmount = it },
                                    onTextFocus = { onInputFocus("tools", it) },
                                    onOpenBrushLab = { brushLabOpen = !brushLabOpen },
                                    // Sprint 29: три инструмента правки в основной панели.
                                    editTool = editTool,
                                    editToolsEnabled = !drawingOnly,
                                    pivot = transformPivot,
                                    editFrame = timelineSnap?.activeIndex ?: 0,
                                    onEditTool = { next ->
                                        editTool = next
                                        VtLog.i("edit", "инструмент правки: ${next?.name ?: "выключен"}")
                                    },
                                    onPivot = { transformPivot = it },
                                    // Спринт 31: FX и символы — те же списки, что уходят в проект.
                                    fxStack = fxStack,
                                    symbols = symbols,
                                    selectedSymbolId = selectedSymbolId,
                                    onFxAdd = { kind ->
                                        val id = (fxStack.maxOfOrNull { it.id } ?: 0) + 1
                                        fxStack = FxStackPolicy.normalize(
                                            fxStack + FxLayerSpec(id, "${kind.label} $id", kind),
                                        )
                                        VtLog.i("fx", "добавлен эффект ${kind.name}#$id, стек=${fxStack.size}")
                                    },
                                    onFxToggle = { id ->
                                        fxStack = fxStack.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
                                        VtLog.i("fx", "переключён эффект #$id")
                                    },
                                    onFxRemove = { id ->
                                        fxStack = fxStack.filterNot { it.id == id }
                                        VtLog.i("fx", "удалён эффект #$id")
                                    },
                                    onSymbolAdd = {
                                        val id = SymbolLibraryPolicy.nextId(symbols)
                                        val spec = SymbolSpec(
                                            id = id,
                                            name = "Symbol $id",
                                            startFrame = timelineSnap?.activeIndex ?: 0,
                                            lengthFrames = 12,
                                        )
                                        symbols = symbols + spec
                                        selectedSymbolId = id
                                        VtLog.i("fx", "добавлен символ #$id @ кадр ${spec.startFrame}")
                                    },
                                    onSymbolLoop = { id ->
                                        symbols = symbols.map { if (it.id == id) it.copy(loop = !it.loop) else it }
                                    },
                                    onSymbolSelect = { id -> selectedSymbolId = id },
                                )
                                StudioSplitterVertical { dx -> leftDockWidth = (leftDockWidth + dx.dp).coerceIn(220.dp, 420.dp) }
                                if (brushLabOpen) {
                                    BrushLabPanel(
                                        preset = remember(labRevision) { brushLab.current },
                                        enabled = interactiveReady,
                                        canUndo = brushLab.canUndo,
                                        canRedo = brushLab.canRedo,
                                        presets = labPresets,
                                        status = labStatus,
                                        qr = labQr,
                                        qrText = labQrText,
                                        onUndo = {
                                            if (brushLab.undo()) {
                                                labRevision++
                                                applyPreset(brushLab.current)
                                            }
                                        },
                                        onRedo = {
                                            if (brushLab.redo()) {
                                                labRevision++
                                                applyPreset(brushLab.current)
                                            }
                                        },
                                        onClose = { brushLabOpen = false },
                                        onEdit = { transform ->
                                            if (brushLab.edit(transform)) {
                                                labRevision++
                                                applyPreset(brushLab.current)
                                            }
                                        },
                                        onPickPreset = { preset ->
                                            if (brushLab.replace(preset)) {
                                                labRevision++
                                                applyPreset(preset)
                                                labStatus = "Пресет \"${preset.name}\" применён"
                                            }
                                        },
                                        onSavePreset = {
                                            val current = brushLab.current
                                            when (val saved = brushStore.save(current)) {
                                                is BrushPresetResult.Ok -> {
                                                    labPresets = brushStore.list()
                                                    labStatus = "Сохранено: ${current.name}"
                                                }
                                                is BrushPresetResult.Error -> labStatus = saved.message
                                            }
                                        },
                                        onDeletePreset = {
                                            val current = brushLab.current
                                            brushStore.delete(current)
                                            labPresets = brushStore.list()
                                            labStatus = "Удалено из библиотеки: ${current.name}"
                                        },
                                        onExport = {
                                            val current = brushLab.current
                                            val chosen = SystemFileDialogs.save(
                                                title = "Экспорт пресета кисти",
                                                defaultExtension = "vtbrush",
                                                suggestedName = BrushPresetFormat.fileNameFor(current),
                                                filters = listOf(FileFilterSpec.of("Пресет кисти (*.vtbrush)", "*.vtbrush")),
                                            )
                                            if (chosen != null) {
                                                val target = SystemFileDialogs.withExtension(chosen, "vtbrush")
                                                labStatus = when (val written = brushStore.export(current, target)) {
                                                    is BrushPresetResult.Ok -> "Экспортировано: ${target.fileName}"
                                                    is BrushPresetResult.Error -> written.message
                                                }
                                            }
                                        },
                                        onImport = {
                                            val chosen = SystemFileDialogs.open(
                                                "Импорт пресета кисти",
                                                listOf(FileFilterSpec.of("Пресет кисти (*.vtbrush)", "*.vtbrush")),
                                            )
                                            if (chosen != null) {
                                                when (val imported = brushStore.import(chosen)) {
                                                    is BrushPresetResult.Ok -> {
                                                        labPresets = brushStore.list()
                                                        brushLab.replace(imported.preset)
                                                        labRevision++
                                                        applyPreset(imported.preset)
                                                        labStatus = "Импортировано: ${imported.preset.name}"
                                                    }
                                                    is BrushPresetResult.Error -> labStatus = imported.message
                                                }
                                            }
                                        },
                                        onShowQr = {
                                            labQr = when (val encoded = BrushPresetCodec.encodeQr(brushLab.current)) {
                                                is QrEncodeResult.Ok -> encoded.matrix
                                                is QrEncodeResult.Error -> {
                                                    labStatus = encoded.message
                                                    null
                                                }
                                            }
                                            if (labQr != null) labQrText = BrushPresetCodec.encodeCompact(brushLab.current)
                                        },
                                        onSaveQrPng = {
                                            val chosen = SystemFileDialogs.save(
                                                title = "Сохранить QR пресета",
                                                defaultExtension = "png",
                                                suggestedName = "brush-qr",
                                                filters = listOf(FileFilterSpec.of("PNG (*.png)", "*.png")),
                                            )
                                            if (chosen != null) {
                                                val target = SystemFileDialogs.withExtension(chosen, "png")
                                                labStatus = QrPng.writePresetQr(brushLab.current, target)
                                                    ?: "QR сохранён: ${target.fileName}"
                                            }
                                        },
                                        onImportQr = {
                                            val chosen = SystemFileDialogs.open(
                                                "Импорт пресета из QR (PNG)",
                                                listOf(FileFilterSpec.of("PNG (*.png)", "*.png")),
                                            )
                                            if (chosen != null) {
                                                when (val imported = QrPng.readPreset(chosen)) {
                                                    is BrushPresetResult.Ok -> {
                                                        brushLab.replace(imported.preset)
                                                        labRevision++
                                                        applyPreset(imported.preset)
                                                        labStatus = "Из QR: ${imported.preset.name}"
                                                    }
                                                    is BrushPresetResult.Error -> labStatus = imported.message
                                                }
                                            }
                                        },
                                        onImportQrText = {
                                            when (val imported = BrushPresetCodec.decodeCompact(labQrText)) {
                                                is BrushPresetResult.Ok -> {
                                                    brushLab.replace(imported.preset)
                                                    labRevision++
                                                    applyPreset(imported.preset)
                                                    labStatus = "Из строки QR: ${imported.preset.name}"
                                                }
                                                is BrushPresetResult.Error -> labStatus = imported.message
                                            }
                                        },
                                        onQrText = { labQrText = it },
                                    )
                                    StudioVHairline()
                                }
                                Column(Modifier.weight(1f).fillMaxHeight()) {
                                    Row(
                                        Modifier.fillMaxWidth().height(28.dp).background(StudioPalette.Surface)
                                            .padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        StudioChip("Project", !isolatedLayerTab, interactiveReady) {
                                            if (isolatedLayerTab && preview?.showSelectedLayerInIsolation(false) == true) {
                                                isolatedLayerTab = false
                                            }
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        val selected = selectedLayerRecord(layerPanel)?.layer
                                        StudioChip(
                                            // Полное имя слоя: обрезка «Layer: ИмяСло…» не давала
                                            // понять, что за слой открыт в изоляции.
                                            if (selected == null) "Isolated Layer" else "Layer: ${selected.name}",
                                            isolatedLayerTab,
                                            interactiveReady && selected != null,
                                        ) {
                                            if (!isolatedLayerTab && preview?.showSelectedLayerInIsolation(true) == true) {
                                                isolatedLayerTab = true
                                            }
                                        }
                                        Spacer(Modifier.weight(1f))
                                        val notice = metadataMessage
                                        if (notice != null) {
                                            Text(notice, fontSize = 10.sp, color = StudioPalette.TextDim, maxLines = 1)
                                        }
                                    }
                                    StudioHairline()
                                    Box(Modifier.weight(1f).fillMaxWidth().background(StudioPalette.CanvasBackdrop)) {
                                        if (preview != null) {
                                            SwingPanel(factory = { preview }, modifier = Modifier.fillMaxSize())
                                        } else {
                                            Text(
                                                "Native startup failed: ${startup?.exceptionOrNull()?.message}",
                                                color = StudioPalette.Danger,
                                                modifier = Modifier.padding(16.dp),
                                            )
                                        }
                                    }
                                    StudioStatusBar(
                                        geometry = geometryText,
                                        rotationText = "Rotation ${"%.2f".format(camera.rotationDeg)}°",
                                        zoomText = zoomLabel(camera.zoom),
                                        message = metadataMessage,
                                        samplesText = if (metadataBusy) "Working…" else "",
                                        trailing = {
                                            // Выход из «холст замер, управление пропало»: пересоздать
                                            // превью с тем же документом, не открывая новый проект.
                                            if (layerPanel.error != null) {
                                                StudioChip("Перезапустить превью", false, !metadataBusy) {
                                                    preview?.retryAfterFailure()
                                                }
                                                androidx.compose.foundation.layout.Spacer(
                                                    androidx.compose.ui.Modifier.width(8.dp),
                                                )
                                            }
                                        },
                                    )
                                }
                                StudioSplitterVertical { dx -> rightDockWidth = (rightDockWidth - dx.dp).coerceIn(220.dp, 460.dp) }
                                Column(Modifier.width(rightDockWidth.coerceIn(220.dp, 460.dp)).fillMaxHeight()) {
                                    StudioLayersDock(
                                        panel = layerPanel,
                                        hasSession = hasSession,
                                        compositeMode = preview?.compositeSession == true,
                                        enabled = interactiveReady,
                                        collapsedGroups = collapsedGroups,
                                        onToggleGroup = { id ->
                                            collapsedGroups = if (id in collapsedGroups) collapsedGroups - id
                                            else collapsedGroups + id
                                        },
                                        onSelect = { preview?.selectLayer(it) },
                                        onToggleVisibility = { preview?.toggleLayerVisibility(it) },
                                        onToggleLock = { id -> preview?.toggleLayerLock(id) },
                                        onMove = { idx, delta -> preview?.reorderLayer(idx, delta) },
                                        onDrop = { id, target -> preview?.moveLayerByDrop(id, target) },
                                        onMoveOut = { id -> preview?.moveLayerOutOfGroup(id) },
                                        onSetOpacity = { idx, value -> preview?.setLayerOpacity(idx, value) },
                                        onAddLayer = { preview?.addLayer() },
                                        onAddGroup = { preview?.addGroup() },
                                        onGroupSelection = { ids -> preview?.groupLayers(ids) },
                                        onDeleteLayer = { index -> preview?.deleteLayer(index) },
                                        onRename = { id, name -> preview?.renameLayer(id, name) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            if (!drawingOnly) {
                                StudioSplitterHorizontal { dy ->
                                    timelineTracksHeight = (timelineTracksHeight - dy.dp).coerceIn(88.dp, 420.dp)
                                }
                            }
                            // Sprint 26, блок 5: баннер восстановления после сбоя. Показывается
                            // только когда recovery новее файла проекта; данные не подменяются молча.
                            val pendingRecovery = recoveryCandidate
                            if (!drawingOnly && pendingRecovery != null) {
                                Row(
                                    Modifier.fillMaxWidth().background(StudioPalette.PanelRaised)
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "Найден несохранённый вариант после сбоя: ${pendingRecovery.fileName}",
                                        fontSize = 10.sp,
                                        color = StudioPalette.Text,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    StudioChip("Восстановить", true) {
                                        VtLog.w("recovery", "восстановление: $pendingRecovery")
                                        pendingProjectFile = pendingRecovery.toAbsolutePath().toString()
                                        pendingPsdOpen = null
                                        recoveryCandidate = null
                                        metadataMessage = "Открыт recovery-файл: сохраните его как проект"
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    StudioChip("Удалить", false) {
                                        val original = preview?.activeProjectPath
                                        if (original != null) AutosavePolicy.clearRecovery(original)
                                        recoveryCandidate = null
                                        VtLog.i("recovery", "recovery-файл удалён пользователем")
                                    }
                                }
                            }
                            if (!drawingOnly) StudioTimelineDock(
                                tracksHeight = timelineTracksHeight,
                                settings = timelineSettings,
                                payloads = editPayloads,
                                onPayloads = { updated ->
                                    // Правка сетки приходит из панели: пишем в историю байтами,
                                    // чтобы Ctrl+Z возвращал ровно то состояние, что было.
                                    if (editHistory.push("сетка", editPayloads, updated)) {
                                        editHistoryVersion += 1
                                    }
                                    editPayloads = updated
                                },
                                onSettings = { updated ->
                                    timelineSettings = updated
                                    VtLog.i(
                                        "timeline",
                                        "режим=${updated.mode.name}, промежутки=${updated.gapFill.name}, " +
                                            "кривая=${updated.curve.name}, ключей=${updated.sortedKeys.size}",
                                    )
                                },
                                onToggleKeyAt = { frame ->
                                    val key = TimelineKey(frame, KeyKind.TRANSFORM)
                                    val exists = timelineSettings.sortedKeys.any { it.frame == frame && it.kind == KeyKind.TRANSFORM }
                                    timelineSettings = if (exists) {
                                        timelineSettings.copy(keys = timelineSettings.keys.filterNot { it.frame == frame && it.kind == KeyKind.TRANSFORM })
                                    } else {
                                        timelineSettings.withKey(key)
                                    }
                                    VtLog.i("timeline", "ключ трансформа на кадре ${frame + 1}: ${if (exists) "убран" else "добавлен"}")
                                },
                                sceneName = sceneName,
                                timeline = timelineSnap,
                                panel = layerPanel,
                                hasSession = hasSession,
                                enabled = interactiveReady,
                                playing = timelinePlaying,
                                onionSkin = onionSkin,
                                loop = loopPlayback,
                                fps = exportFps,
                                actualFps = measuredPlaybackFps,
                                loopIn = loopIn,
                                loopOut = loopOut,
                                onMarkIn = { loopIn = timelineSnap?.activeIndex ?: 0 },
                                onMarkOut = { loopOut = timelineSnap?.activeIndex ?: 0 },
                                onRippleDelete = { frames -> preview?.rippleDeleteFrames(frames) == true },
                                onSeek = { index ->
                                    val p = preview
                                    if (p != null && editorReady() && !timelinePlaying) {
                                        p.applyTimelineAction(RendererPreview.WorkingTimelineAction.SEEK, index)
                                    }
                                },
                                onStep = { stepFrame(it) },
                                onTogglePlay = { toggleTimelinePlay() },
                                onToggleOnion = { onionSkin = !onionSkin },
                                onToggleLoop = { loopPlayback = !loopPlayback },
                                onSelectFps = { exportFps = it },
                                onSelectLayer = { preview?.selectLayer(it) },
                                onAddBlank = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.ADD_BLANK)
                                },
                                onDuplicate = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.DUPLICATE)
                                },
                                onDelete = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.DELETE)
                                },
                                onExtend = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.HOLD)
                                },
                                onAddCel = { preview?.addCelForSelectedLayer() },
                                onDuplicateCel = { preview?.duplicateCelForSelectedLayer() },
                                onExtendCel = { preview?.extendCelForSelectedLayer() },
                                onDeleteCel = { preview?.deleteCelForSelectedLayer() },
                                onClearLayer = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.CLEAR_CEL)
                                },
                                onPrevKey = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.PREV_KEY)
                                },
                                onNextKey = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.NEXT_KEY)
                                },
                                onUndoTimeline = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.UNDO)
                                },
                                onRedoTimeline = {
                                    preview?.applyTimelineAction(RendererPreview.WorkingTimelineAction.REDO)
                                },
                                onion = onionSettings,
                                playResolution = playResolution,
                                curve = selectedLayerRecord(layerPanel)?.layer?.id
                                    ?.let { id -> timelineSnap?.curves?.get(id) },
                                curveLayerName = selectedLayerRecord(layerPanel)?.layer?.name?.ifBlank { "Layer" } ?: "Layer",
                                onOnionSettings = { next ->
                                    onionSettings = next
                                    onionSkin = next.enabled
                                },
                                onSelectPlayResolution = { playResolution = it },
                                onChangeCurve = { curve ->
                                    val id = selectedLayerRecord(layerPanel)?.layer?.id
                                    if (id != null) preview?.setLayerCurve(id, curve)
                                },
                                onResizeCelStart = { layerId, frameIndex, newStart ->
                                    preview?.resizeCelGroupLeft(layerId, frameIndex, newStart)
                                },
                                onResizeCel = { layerId, frameIndex, newLength ->
                                    preview?.resizeCelGroup(layerId, frameIndex, newLength)
                                },
                                onStepCelLength = { layerId, frameIndex, delta ->
                                    preview?.stepCelGroupLength(layerId, frameIndex, delta)
                                },
                                onShiftCelGroup = { groupId, delta ->
                                    preview?.shiftCelGroup(groupId, delta)
                                },
                            )
                        }
                    }
                    if (newProjectOpen) {
                        // Отдельное окно, а не оверлей: тяжёлый AWT-холст рисуется поверх
                        // Compose-контента, и модалка внутри главного окна оказывалась под ним.
                        DialogWindow(
                            onCloseRequest = { newProjectOpen = false },
                            title = "New Project",
                            state = rememberDialogState(size = androidx.compose.ui.unit.DpSize(620.dp, 660.dp)),
                            resizable = false,
                        ) {
                            NewProjectDialog(
                                initial = projectConfig,
                                onCreate = { startNewProject(it) },
                                onDismiss = { newProjectOpen = false },
                                onTextFocus = onInputFocus,
                                scrim = false,
                            )
                        }
                    }
                    if (showExportDialog) {
                        DialogWindow(
                            onCloseRequest = { showExportDialog = false },
                            title = "Export",
                            // Sprint 25: окно и карточка одного размера. Раньше карточка
                            // ограничивалась 560 dp по ширине и «по содержимому» по высоте —
                            // внутри 600×660 она выглядела маленькой тёмной панелью среди
                            // серых полей (затемняющий scrim нужен оверлею, а не окну).
                            state = rememberDialogState(size = androidx.compose.ui.unit.DpSize(560.dp, 640.dp)),
                            resizable = true,
                        ) {
                            StudioExportDialog(
                                format = exportFormat,
                                fps = exportFps,
                                frameCount = timelineSnap?.frameCount ?: 1,
                                range = exportRange,
                                canvas = canvasGeometry,
                                activeIndex = timelineSnap?.activeIndex ?: 0,
                                onFormat = { exportFormat = it },
                                onFps = { exportFps = it.coerceIn(1, 60) },
                                onRange = { exportRange = it },
                                onExport = {
                                    showExportDialog = false
                                    exportSession(exportFormat, exportRange)
                                },
                                onDismiss = { showExportDialog = false },
                            )
                        }
                    }
                    // Справка — в отдельном окне, не оверлеем: heavyweight D3D-холст рисуется
                    // поверх Compose-контента, поэтому раздел Hotkeys «уезжал под холст».
                    if (showAbout) {
                        DialogWindow(
                            onCloseRequest = { showAbout = false },
                            title = "About VibeToon",
                            state = rememberDialogState(size = androidx.compose.ui.unit.DpSize(460.dp, 320.dp)),
                            resizable = false,
                        ) {
                            AboutPanel(onDismiss = { showAbout = false })
                        }
                    }
                    if (showSettings) {
                        // Отдельное окно по той же причине, что Help/About: D3D-холст
                        // рисуется поверх Compose-оверлеев главного окна.
                        DialogWindow(
                            onCloseRequest = { showSettings = false },
                            title = "VibeToon · Settings",
                            state = rememberDialogState(size = androidx.compose.ui.unit.DpSize(520.dp, 460.dp)),
                            resizable = false,
                        ) {
                            SettingsPanel(
                                initial = pressureSettings,
                                onChange = { next ->
                                    pressureSettings = next
                                    PressureSettings.save(next)
                                },
                                onDismiss = { showSettings = false },
                            )
                        }
                    }
                    if (showShortcuts) {
                        DialogWindow(
                            onCloseRequest = { showShortcuts = false },
                            title = "VibeToon · Горячие клавиши",
                            state = rememberDialogState(size = androidx.compose.ui.unit.DpSize(700.dp, 620.dp)),
                            resizable = true,
                        ) {
                            ShortcutsOverlay(
                                registry = shortcuts,
                                revision = hotkeyRevision,
                                capture = hotkeyCapture,
                                onCapture = { hotkeyCapture = it },
                                onChanged = { hotkeyRevision++ },
                                onDismiss = { hotkeyCapture = null; showShortcuts = false },
                            )
                        }
                    }
                    if (!triangle) StudioWindowResizeHandles(window = awtWindow)
                    // Заставка поверх всего: пользователь видит лого и этапы прогрева.
                    if (!startupReady) StartupSplash(warmupStage, warmupProgress)
                }
            }
        }
    }
}

/**
 * Раскладко-независимый код клавиши для хоткеев.
 *
 * Windows с русской (и любой нелатинской) раскладкой отдаёт для буквенных клавиш либо
 * `VK_UNDEFINED`, либо коды вне диапазона `VK_A..VK_Z` — и тогда `Ctrl+Z`, `Ctrl+S`,
 * `Ctrl+O`, `Ctrl+N` молча не находили действие: «ctrl+клавиша не работает». Здесь символ
 * раскладки переводится в латинский VK по позиции клавиши (ЙЦУКЕН = QWERTY), поэтому
 * `Ctrl+Я` = `Ctrl+Z`, а `Ctrl+Ы` = `Ctrl+S`.
 *
 * Приоритет у управляющих символов: с зажатым Ctrl буква приходит кодом 1..26 вне
 * зависимости от раскладки — это самый надёжный сигнал.
 */
private val CYRILLIC_TO_KEY: Map<Char, Int> = mapOf(
    'й' to java.awt.event.KeyEvent.VK_Q,
    'ц' to java.awt.event.KeyEvent.VK_W,
    'у' to java.awt.event.KeyEvent.VK_E,
    'к' to java.awt.event.KeyEvent.VK_R,
    'е' to java.awt.event.KeyEvent.VK_T,
    'н' to java.awt.event.KeyEvent.VK_Y,
    'г' to java.awt.event.KeyEvent.VK_U,
    'ш' to java.awt.event.KeyEvent.VK_I,
    'щ' to java.awt.event.KeyEvent.VK_O,
    'з' to java.awt.event.KeyEvent.VK_P,
    'х' to java.awt.event.KeyEvent.VK_OPEN_BRACKET,
    'ъ' to java.awt.event.KeyEvent.VK_CLOSE_BRACKET,
    'ф' to java.awt.event.KeyEvent.VK_A,
    'ы' to java.awt.event.KeyEvent.VK_S,
    'в' to java.awt.event.KeyEvent.VK_D,
    'а' to java.awt.event.KeyEvent.VK_F,
    'п' to java.awt.event.KeyEvent.VK_G,
    'р' to java.awt.event.KeyEvent.VK_H,
    'о' to java.awt.event.KeyEvent.VK_J,
    'л' to java.awt.event.KeyEvent.VK_K,
    'д' to java.awt.event.KeyEvent.VK_L,
    'ж' to java.awt.event.KeyEvent.VK_SEMICOLON,
    'э' to java.awt.event.KeyEvent.VK_QUOTE,
    'я' to java.awt.event.KeyEvent.VK_Z,
    'ч' to java.awt.event.KeyEvent.VK_X,
    'с' to java.awt.event.KeyEvent.VK_C,
    'м' to java.awt.event.KeyEvent.VK_V,
    'и' to java.awt.event.KeyEvent.VK_B,
    'т' to java.awt.event.KeyEvent.VK_N,
    'ь' to java.awt.event.KeyEvent.VK_M,
    'б' to java.awt.event.KeyEvent.VK_COMMA,
    'ю' to java.awt.event.KeyEvent.VK_PERIOD,
    'ё' to java.awt.event.KeyEvent.VK_BACK_QUOTE,
)

internal fun layoutKeyCode(event: java.awt.event.KeyEvent): Int {
    val typed = event.keyChar
    if (typed != java.awt.event.KeyEvent.CHAR_UNDEFINED && typed.code != 0) {
        if (typed.code in 1..26 && (event.isControlDown || event.isAltDown)) {
            // Ctrl+буква: код символа совпадает с позицией клавиши A..Z и не зависит
            // от раскладки. Без модификатора такие коды — это Tab/Enter и их не трогаем.
            return java.awt.event.KeyEvent.VK_A + typed.code - 1
        }
        val ch = typed.lowercaseChar()
        CYRILLIC_TO_KEY[ch]?.let { return it }
        if (ch in 'a'..'z') return java.awt.event.KeyEvent.VK_A + (ch - 'a')
        if (ch in '0'..'9') return java.awt.event.KeyEvent.VK_0 + (ch - '0')
        when (ch) {
            '-' -> return java.awt.event.KeyEvent.VK_MINUS
            '=', '+' -> return java.awt.event.KeyEvent.VK_EQUALS
            '.' -> return java.awt.event.KeyEvent.VK_PERIOD
            ',' -> return java.awt.event.KeyEvent.VK_COMMA
            '/' -> return java.awt.event.KeyEvent.VK_SLASH
            ' ' -> return java.awt.event.KeyEvent.VK_SPACE
        }
    }
    val direct = event.keyCode
    return if (direct == java.awt.event.KeyEvent.VK_UNDEFINED) 0 else direct
}
