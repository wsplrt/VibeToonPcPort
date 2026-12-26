package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Панель инструментов правки (sprint 27): `TRANSFORM`/`MESH`/`WARP`.
 *
 * Здесь живёт то, что нужно увидеть до всякой нативной отрисовки:
 *  * какая рамка/параметры сейчас действуют на активном кадре (с учётом [GapFillMode]);
 *  * превью сетки деформации — рисуется той же функцией [DeformGrid.warp], которой потом
 *    считается деформация, поэтому «превью одно, результат другой» не бывает;
 *  * кнопки «ключ на этом кадре» — они идут через [EditPipeline] и существующий upsert
 *    ключей ([TimelineSettings.withKey]), то есть попадают и в полосу ключей, и в sidecar.
 */
@Composable
internal fun StudioEditKeysPanel(
    settings: TimelineSettings,
    payloads: EditPayloads,
    frame: Int,
    enabled: Boolean,
    onAddKey: (KeyKind) -> Unit = {},
    onResetGrid: (KeyKind) -> Unit = {},
    onClearKeys: (KeyKind) -> Unit = {},
) {
    val transform = EditPipeline.transformFor(settings, payloads, frame)
    val mesh = EditPipeline.gridFor(settings, payloads, frame, KeyKind.MESH)
    val activeKeys = settings.sortedKeys.filter { it.frame == frame }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Правка кадра $frame",
                color = StudioPalette.TextDim,
                fontSize = 10.sp,
                modifier = Modifier.width(96.dp),
            )
            for (kind in listOf(KeyKind.TRANSFORM, KeyKind.MESH, KeyKind.WARP)) {
                val present = activeKeys.any { it.kind == kind }
                StudioChip(
                    label = (if (present) "● " else "+ ") + kind.label,
                    selected = present,
                    enabled = enabled,
                    onClick = { if (present) onClearKeys(kind) else onAddKey(kind) },
                )
                Spacer(Modifier.width(4.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Мини-превью сетки: узлы и линии, посчитанные тем же warp(), что и деформация.
            Canvas(
                Modifier
                    .width(84.dp)
                    .height(84.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(StudioPalette.Sunken)
                    .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(4.dp))
                    .padding(6.dp),
            ) {
                fun point(col: Int, row: Int): Offset {
                    val base = mesh.templatePoint(col, row)
                    val warped = mesh.warp(base.x, base.y)
                    return Offset(warped.x * size.width, warped.y * size.height)
                }
                for (row in 0 until mesh.rows) {
                    for (col in 0 until mesh.cols - 1) {
                        drawLine(StudioPalette.BorderSoft, point(col, row), point(col + 1, row), strokeWidth = 1f)
                    }
                }
                for (col in 0 until mesh.cols) {
                    for (row in 0 until mesh.rows - 1) {
                        drawLine(StudioPalette.BorderSoft, point(col, row), point(col, row + 1), strokeWidth = 1f)
                    }
                }
                // Узлы: сдвинутые подсвечены акцентом — видно, что именно правили.
                for (node in mesh.nodes) {
                    val p = point(node.col, node.row)
                    val moved = node.dx != 0f || node.dy != 0f
                    drawCircle(
                        color = if (moved) StudioPalette.AccentCel else StudioPalette.TextDim,
                        radius = if (moved) 2.5f else 1.5f,
                        center = p,
                    )
                }
                if (!mesh.isIdentity) {
                    // Рамка вокруг превью: деформация активна, это не шаблон.
                    drawRect(
                        color = StudioPalette.Accent,
                        topLeft = Offset(0f, 0f),
                        size = size,
                        style = Stroke(width = 1f),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.fillMaxWidth()) {
                Text(
                    TransformPolicy.describe(transform),
                    color = StudioPalette.Text,
                    fontSize = 10.sp,
                )
                Text(
                    if (mesh.isIdentity) "Сетка ${mesh.cols}×${mesh.rows}: без деформации"
                    else "Сетка ${mesh.cols}×${mesh.rows}: узлов изменено " + mesh.nodes.count { it.dx != 0f || it.dy != 0f },
                    color = StudioPalette.TextDim,
                    fontSize = 10.sp,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    StudioChip(
                        label = "Сброс сетки",
                        selected = false,
                        enabled = enabled && !mesh.isIdentity,
                        onClick = { onResetGrid(KeyKind.MESH) },
                    )
                    StudioChip(
                        label = "Сброс warp",
                        selected = false,
                        enabled = enabled,
                        onClick = { onResetGrid(KeyKind.WARP) },
                    )
                }
            }
        }
    }
}
