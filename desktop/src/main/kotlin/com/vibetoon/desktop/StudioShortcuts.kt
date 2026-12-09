package com.vibetoon.desktop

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/** Keyboard map shown by F1 / Help, and the single source of truth for the shortcut list. */
internal data class StudioShortcut(val keys: String, val action: String)

internal val STUDIO_SHORTCUTS: List<Pair<String, List<StudioShortcut>>> = listOf(
    "Tools" to listOf(
        StudioShortcut("B", "Brush"),
        StudioShortcut("M", "Marker"),
        StudioShortcut("E", "Eraser"),
        StudioShortcut("I", "Eyedropper"),
        StudioShortcut("H", "Pan (drag canvas)"),
        StudioShortcut("Z", "Zoom (click to zoom in, Alt-click out)"),
        StudioShortcut("[ / ]", "Decrease / increase brush size"),
        StudioShortcut("Esc", "Back to Brush"),
    ),
    "Edit" to listOf(
        StudioShortcut("Ctrl+Z", "Undo stroke edit"),
        StudioShortcut("Ctrl+Shift+Z / Ctrl+Y", "Redo stroke edit"),
        StudioShortcut("Ctrl+N", "New project"),
        StudioShortcut("Ctrl+O", "Open PSD"),
        StudioShortcut("Ctrl+S", "Save session metadata"),
    ),
    "Animation" to listOf(
        StudioShortcut("Left / Right", "Previous / next frame"),
        StudioShortcut("Space", "Play / pause timeline"),
        StudioShortcut("+ / -", "Zoom in / out"),
        StudioShortcut("Ctrl+0 / 0", "Reset view / 100% zoom"),
        StudioShortcut("F1", "This shortcut list"),
    ),
)

@Composable
internal fun ShortcutsOverlay(onDismiss: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xA6000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(560.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(StudioPalette.Panel)
                .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(6.dp))
                .padding(16.dp),
        ) {
            Text("Keyboard Shortcuts", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Spacer(Modifier.height(10.dp))
            Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                for ((group, entries) in STUDIO_SHORTCUTS) {
                    Text(
                        group.uppercase(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = StudioPalette.TextDim,
                        modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                    )
                    for (entry in entries) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(entry.action, fontSize = 11.sp, color = StudioPalette.Text)
                            Text(entry.keys, fontSize = 11.sp, color = StudioPalette.TextDim)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = onDismiss) { Text("Close", fontSize = 12.sp) }
            }
        }
    }
}

/** Small clickable text link used in dock headers. */
@Composable
internal fun StudioLink(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 11.sp,
        color = if (enabled) StudioPalette.AccentCel else StudioPalette.TextDisabled,
        modifier = Modifier.clip(RoundedCornerShape(3.dp)).clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}
