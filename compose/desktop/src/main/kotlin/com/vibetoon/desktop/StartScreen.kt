package com.vibetoon.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Checkbox
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.TextField
import androidx.compose.material.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Карточка недавнего проекта. Эскиз рисуется Compose-изображением: раньше здесь стоял
 * SwingPanel (тяжёлый AWT-компонент), который в списке с прокруткой перекрывал соседние
 * карточки и «показывал не то».
 */
@Composable
private fun RecentProjectCard(
    entry: RecentProjectEntry,
    enabled: Boolean,
    onOpen: () -> Unit,
    paused: Boolean = false,
) {
    var hovered by remember(entry.path) { mutableStateOf(false) }
    // Спринт 33: пока окно двигают, карточка берёт только уже готовый эскиз: новое
    // декодирование Base64-PNG на EDT — самая дорогая часть обновления стартового экрана.
    val bitmap = StartScreenThumbnails.bitmap(entry, paused)
    val highlighted = hovered && !paused
    val folder = remember(entry.path) {
        runCatching { java.nio.file.Path.of(entry.path).parent?.fileName?.toString() }.getOrNull().orEmpty()
    }
    Column(
        Modifier.width(196.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (highlighted) StudioPalette.PanelRaised else StudioPalette.Panel)
            .border(1.dp, if (highlighted) StudioPalette.Accent else StudioPalette.Border, RoundedCornerShape(4.dp))
            .clickable(enabled = enabled) { onOpen() }
            .padding(6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(3.dp))
                .background(Color(0xFF1A1A1A)),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Medium,
                )
            } else {
                Text("—", fontSize = 20.sp, color = StudioPalette.TextDisabled)
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            entry.title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = StudioPalette.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            if (folder.isNotEmpty()) "${entry.dimensionsLabel} · $folder" else entry.dimensionsLabel,
            fontSize = 10.sp,
            color = StudioPalette.TextDisabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            entry.path,
            fontSize = 9.sp,
            color = StudioPalette.TextDisabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Спринт 33: кэш эскизов карточек проектов.
 *
 * Декодирование Base64-PNG (`RecentProjectsStore.decodeThumbnailBase64` + `toComposeImageBitmap`)
 * — самая дорогая операция обновления стартового экрана. Пока окно двигает система
 * ([WindowDragPause]), новые эскизы не декодируются: карточки показывают уже готовые, а
 * остальные — заглушку. После жеста следующая рекомпозиция доделывает работу.
 */
internal object StartScreenThumbnails {

    private const val LIMIT = 32

    private val cache = object : LinkedHashMap<String, ImageBitmap>(LIMIT, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>): Boolean =
            size > LIMIT
    }

    /** Сколько эскизов уже готово (диагностика и тесты). */
    internal fun cachedCount(): Int = synchronized(cache) { cache.size }

    internal fun clearCache() {
        synchronized(cache) { cache.clear() }
    }

    private fun key(entry: RecentProjectEntry): String = entry.path + "#" + entry.thumbnailPngBase64.hashCode()

    /**
     * Готовый эскиз карточки.
     *
     * @param paused идёт жест окна: декодировать новое нельзя, отдаём только кэш
     */
    fun bitmap(entry: RecentProjectEntry, paused: Boolean): ImageBitmap? {
        // У записи без эскиза (`thumbnailPngBase64 == null`) работы нет вовсе.
        if (entry.thumbnailPngBase64.isNullOrEmpty()) return null
        val key = key(entry)
        synchronized(cache) { cache[key] }?.let { return it }
        if (paused) {
            // Пауза: работу по декодированию откладываем до конца жеста окна.
            WindowDragPause.shouldDefer()
            return null
        }
        val decoded = RecentProjectsStore.decodeThumbnailBase64(entry.thumbnailPngBase64)
            ?.let { image -> runCatching { image.toComposeImageBitmap() }.getOrNull() }
            ?: return null
        synchronized(cache) { cache[key] = decoded }
        return decoded
    }
}

/**
 * Start screen shown only for an interactive launch without a PSD argument.
 * Automated smoke modes never reach here, so CI smoke captures keep their canvas.
 */
@Composable
internal fun StartScreen(
    recent: List<RecentProjectEntry>,
    enabled: Boolean,
    onNewProject: () -> Unit,
    onOpenImage: () -> Unit,
    onOpenProject: () -> Unit,
    onOpenRecent: (RecentProjectEntry) -> Unit,
    onClearRecent: () -> Unit,
    /**
     * Спринт 33: окно прямо сейчас двигает система, фоновые обновления стартового экрана
     * приостановлены — карточки не декодируют эскизы и не следят за наведением.
     */
    dragPaused: Boolean = false,
) {
    Row(Modifier.fillMaxSize().background(StudioPalette.Window).padding(28.dp)) {
        Column(Modifier.width(300.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource("icons/vibetoon_icon.png"), contentDescription = null, modifier = Modifier.size(34.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("VibeToon", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
                    Text("2D animation & painting studio", fontSize = 11.sp, color = StudioPalette.TextDim)
                }
            }
            Spacer(Modifier.height(26.dp))
            Text("START", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(8.dp))
            StartScreenAction("New Project", "Ctrl+N", "Create a new canvas or animation", enabled, onNewProject)
            Spacer(Modifier.height(8.dp))
            StartScreenAction("Open PSD", "Ctrl+O", "Open a Photoshop PSD document", enabled, onOpenImage)
            Spacer(Modifier.height(8.dp))
            StartScreenAction("Open Project", "", "Open a saved .vtproj project", enabled, onOpenProject)
            Spacer(Modifier.height(24.dp))
            Text("WORKSPACE", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(8.dp))
            Text(
                "Neutral graphite workspace · steel-blue tools · multi-layer cels, " +
                    "nested PSD groups and onion-skinned timeline.",
                fontSize = 11.sp,
                color = StudioPalette.TextDisabled,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "Ctrl+S сохраняет проект в .vtproj и запоминает путь — он сразу появляется в списке справа.",
                fontSize = 10.sp,
                color = StudioPalette.TextDisabled,
            )
        }
        Spacer(Modifier.width(28.dp))
        Column(
            Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF232323)).border(1.dp, StudioPalette.Border, RoundedCornerShape(4.dp))
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("RECENT IMAGES", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
                Spacer(Modifier.weight(1f))
                if (recent.isNotEmpty()) {
                    Text(
                        "Clear",
                        fontSize = 11.sp,
                        color = StudioPalette.TextDim,
                        modifier = Modifier.clip(RoundedCornerShape(3.dp)).clickable(enabled = enabled) { onClearRecent() }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            if (recent.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Пока пусто", fontSize = 13.sp, color = StudioPalette.TextDim)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Открытые PSD и сохранённые проекты (.vtproj) появятся здесь с эскизом и путём к файлу.",
                            fontSize = 11.sp,
                            color = StudioPalette.TextDisabled,
                            modifier = Modifier.width(340.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    for (chunk in recent.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (entry in chunk) {
                                RecentProjectCard(entry, enabled, onOpen = { onOpenRecent(entry) }, paused = dragPaused)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StartScreenAction(title: String, shortcut: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
            .background(StudioPalette.Panel)
            .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(4.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = StudioPalette.Text)
            Spacer(Modifier.height(2.dp))
            Text(description, fontSize = 10.sp, color = StudioPalette.TextDim)
        }
        Text(shortcut, fontSize = 10.sp, color = StudioPalette.TextDisabled)
    }
}

/** In-window modal used by File > New Project and the Start Screen. */
@Composable
internal fun NewProjectDialog(
    initial: NewProjectConfig,
    onCreate: (NewProjectConfig) -> Unit,
    onDismiss: () -> Unit,
    // (идентификатор поля, фокус): диалог сообщает, какое именно поле захватило ввод,
    // иначе три поля на один булев флаг гасили друг друга (см. TextFieldFocusTracker).
    onTextFocus: (String, Boolean) -> Unit = { _, _ -> },
    // false — диалог живёт в собственном окне: затемнение и fillMaxSize там не нужны.
    scrim: Boolean = true,
) {
    var name by remember { mutableStateOf(initial.name) }
    var width by remember { mutableStateOf(initial.width.toString()) }
    var height by remember { mutableStateOf(initial.height.toString()) }
    var fps by remember { mutableStateOf(initial.fps) }
    var transparent by remember { mutableStateOf(initial.transparentBackground) }
    var mode by remember { mutableStateOf(initial.mode) }
    var presetIndex by remember { mutableStateOf(0) }
    val parsedW = width.toIntOrNull()
    val parsedH = height.toIntOrNull()
    val valid = parsedW != null && parsedH != null && parsedW in 16..4096 && parsedH in 16..4096 &&
        parsedW.toLong() * parsedH <= 16_000_000L
    val rootModifier = if (scrim) {
        Modifier.fillMaxSize().background(Color(0xA6000000))
    } else {
        Modifier.fillMaxSize().background(StudioPalette.Panel)
    }
    Box(rootModifier, contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(min = 460.dp, max = 560.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(StudioPalette.Panel)
                .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(6.dp))
                .padding(16.dp),
        ) {
            Text("New Project", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Spacer(Modifier.height(12.dp))
            Text("MODE", fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // Sprint 26: подпись сокращена до «Анимация» — логика, состояние и поведение кнопки
                // (ProjectMode.ANIMATION, тот же пресет/кадры/калька) не менялись; вторая кнопка
                // «Чистое рисование» осталась как была.
                StudioChip("Анимация", mode == ProjectMode.ANIMATION) { mode = ProjectMode.ANIMATION }
                StudioChip("Чистое рисование", mode == ProjectMode.DRAWING) { mode = ProjectMode.DRAWING }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (mode == ProjectMode.DRAWING) {
                    "Один холст без таймлайна: кадры, cel'ы и калька скрыты."
                } else {
                    "Холст + таймлайнер с кадрами и cel'ами; калька и воспроизведение включены."
                },
                fontSize = 10.sp,
                color = StudioPalette.TextDisabled,
            )
            Spacer(Modifier.height(12.dp))
            Text("PRESET", fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            for ((index, preset) in NewProjectConfig.PRESETS.withIndex()) {
                val selected = presetIndex == index
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (selected) StudioPalette.AccentSoft else Color.Transparent)
                        .clickable {
                            presetIndex = index
                            width = preset.width.toString()
                            height = preset.height.toString()
                            fps = preset.fps
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text(
                        preset.title,
                        fontSize = 11.sp,
                        color = if (selected) StudioPalette.Text else StudioPalette.TextDim,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioField("np.Name", "Name", name, Modifier.weight(1f), onTextFocus) { name = it }
                StudioField("np.Width", "Width", width, Modifier.width(92.dp), onTextFocus) {
                    width = it.filter(Char::isDigit).take(4)
                }
                StudioField("np.Height", "Height", height, Modifier.width(92.dp), onTextFocus) {
                    height = it.filter(Char::isDigit).take(4)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("FPS", fontSize = 10.sp, color = StudioPalette.TextDim)
                Spacer(Modifier.width(8.dp))
                for (choice in listOf(12, 24, 25, 30)) {
                    StudioChip("$choice", fps == choice) { fps = choice }
                    Spacer(Modifier.width(4.dp))
                }
                Spacer(Modifier.weight(1f))
                Checkbox(checked = transparent, onCheckedChange = { transparent = it })
                Text("Transparent", fontSize = 11.sp, color = StudioPalette.TextDim)
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel", fontSize = 12.sp) }
                Button(
                    onClick = {
                        onCreate(
                            NewProjectConfig(
                                name = name,
                                width = checkNotNull(parsedW),
                                height = checkNotNull(parsedH),
                                fps = fps,
                                transparentBackground = transparent,
                                backgroundArgb = if (transparent) 0x00000000 else 0xFFFFFFFF.toInt(),
                                mode = mode,
                            ).validated(),
                        )
                    },
                    enabled = valid,
                ) { Text("Create", fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun StudioField(
    focusId: String,
    label: String,
    value: String,
    modifier: Modifier,
    onTextFocus: (String, Boolean) -> Unit,
    onChange: (String) -> Unit,
) {
    Column(modifier.heightIn(min = 52.dp)) {
        TextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = StudioPalette.Text),
            modifier = Modifier.onFocusChanged { onTextFocus(focusId, it.isFocused) },
            colors = TextFieldDefaults.textFieldColors(
                textColor = StudioPalette.Text,
                backgroundColor = StudioPalette.Sunken,
                cursorColor = StudioPalette.AccentCel,
                focusedIndicatorColor = StudioPalette.Accent,
                unfocusedIndicatorColor = StudioPalette.BorderSoft,
            ),
        )
        Text(label, fontSize = 10.sp, color = StudioPalette.TextDim)
    }
}

/** Compact colour swatch used by palette and recent-colour rows. */
@Composable
internal fun StudioSwatch(argb: Int, selected: Boolean, size: Int, onClick: () -> Unit) {
    Box(
        Modifier.size(size.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(argb))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) StudioPalette.AccentCel else StudioPalette.Border,
                shape = RoundedCornerShape(2.dp),
            )
            .clickable { onClick() },
    )
}

/** Read-only legend chip (used for blend mode / pass-through badges). */
@Composable
internal fun StudioBadge(text: String, tone: Int = 0) {
    val background = when (tone) {
        1 -> StudioPalette.AccentCelSoft
        2 -> StudioPalette.AccentSoft
        else -> StudioPalette.PanelRaised
    }
    Text(
        text,
        fontSize = 9.sp,
        color = if (tone == 0) StudioPalette.TextDisabled else StudioPalette.Text,
        modifier = Modifier.clip(RoundedCornerShape(2.dp)).background(background)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}
