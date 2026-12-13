package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import java.util.prefs.Preferences
import kotlin.math.max
import kotlin.math.pow

/**
 * Отклик кисти на нажим пера.
 *
 * Значения подобраны так, чтобы по умолчанию поведение не менялось по сравнению с
 * предыдущими сборками: gamma=1, размер от нажима не зависит, непрозрачность — зависит
 * полностью. Дальше пользователь сам решает, что ему нужно.
 */
internal data class PressureSettings(
    /** Кривая: alpha = pow(pressure, gamma). <1 — «мягкий старт», >1 — «жёсткий». */
    val gamma: Float = 1f,
    /** Насколько радиус оттиска зависит от нажима (0 — никак, 1 — пропорционально). */
    val sizeInfluence: Float = 0f,
    /** Насколько непрозрачность зависит от нажима (0 — никак, 1 — пропорционально). */
    val alphaInfluence: Float = 1f,
) {
    fun sanitized(): PressureSettings = PressureSettings(
        gamma = gamma.takeIf { it.isFinite() }?.coerceIn(MIN_GAMMA, MAX_GAMMA) ?: 1f,
        sizeInfluence = sizeInfluence.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
        alphaInfluence = alphaInfluence.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f,
    )

    /** Давление после кривой: то же, что считает нативный хост. */
    fun shaped(pressure: Float): Float = pressure.coerceIn(0f, 1f).pow(gamma.coerceIn(MIN_GAMMA, MAX_GAMMA))

    fun radiusFactor(pressure: Float): Float = 1f - sizeInfluence * (1f - shaped(pressure))

    fun opacityFactor(pressure: Float): Float = 1f - alphaInfluence * (1f - shaped(pressure))

    companion object {
        const val MIN_GAMMA = 0.2f
        const val MAX_GAMMA = 3f

        private const val KEY_GAMMA = "pressure.gamma"
        private const val KEY_SIZE = "pressure.size"
        private const val KEY_ALPHA = "pressure.alpha"

        /** Настройки переживают перезапуск: лежат в реестре пользователя (java.util.prefs). */
        fun load(): PressureSettings = runCatching {
            val node = Preferences.userRoot().node("vibetoon/pressure")
            PressureSettings(
                gamma = node.getFloat(KEY_GAMMA, 1f),
                sizeInfluence = node.getFloat(KEY_SIZE, 0f),
                alphaInfluence = node.getFloat(KEY_ALPHA, 1f),
            ).sanitized()
        }.getOrDefault(PressureSettings())

        fun save(settings: PressureSettings) {
            val clean = settings.sanitized()
            runCatching {
                val node = Preferences.userRoot().node("vibetoon/pressure")
                node.putFloat(KEY_GAMMA, clean.gamma)
                node.putFloat(KEY_SIZE, clean.sizeInfluence)
                node.putFloat(KEY_ALPHA, clean.alphaInfluence)
                node.flush()
            }.onFailure { VtLog.w("ui", "не удалось сохранить настройки нажима: ${it.message}") }
        }
    }
}

/**
 * Окно настроек (отдельное окно, как Help/About: тяжёлый D3D-холст перекрывает оверлеи
 * внутри главного окна). Сейчас в нём раздел «Нажим пера» с живым предпросмотром.
 */
@Composable
internal fun SettingsPanel(
    initial: PressureSettings,
    onChange: (PressureSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    var settings by remember { mutableStateOf(initial) }

    fun apply(next: PressureSettings) {
        settings = next.sanitized()
        onChange(settings)
    }

    Column(
        Modifier.fillMaxWidth().background(StudioPalette.Window).padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("SETTINGS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.weight(1f))
            StudioChip("Reset", false, true) { apply(PressureSettings()) }
            Spacer(Modifier.width(6.dp))
            StudioChip("Done", false, true) { onDismiss() }
        }
        Spacer(Modifier.height(14.dp))

        Text("Нажим пера", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
        Spacer(Modifier.height(2.dp))
        Text(
            "Как давление пера превращается в размер и непрозрачность мазка. " +
                "Те же значения применяются к планшету, мыши и тач-вводу (у мыши давление 1.0).",
            fontSize = 10.sp,
            color = StudioPalette.TextDisabled,
        )
        Spacer(Modifier.height(10.dp))

        StudioSliderBar(
            label = "Кривая нажима",
            valueText = "γ ${"%.2f".format(settings.gamma)}",
            fraction = (settings.gamma - PressureSettings.MIN_GAMMA) /
                (PressureSettings.MAX_GAMMA - PressureSettings.MIN_GAMMA),
            enabled = true,
            onFraction = { f ->
                apply(settings.copy(gamma = PressureSettings.MIN_GAMMA + f * (PressureSettings.MAX_GAMMA - PressureSettings.MIN_GAMMA)))
            },
        )
        Spacer(Modifier.height(4.dp))
        StudioSliderBar(
            label = "Давление → размер",
            valueText = "${(settings.sizeInfluence * 100f).toInt()}%",
            fraction = settings.sizeInfluence,
            enabled = true,
            onFraction = { apply(settings.copy(sizeInfluence = it)) },
        )
        Spacer(Modifier.height(4.dp))
        StudioSliderBar(
            label = "Давление → прозрачность",
            valueText = "${(settings.alphaInfluence * 100f).toInt()}%",
            fraction = settings.alphaInfluence,
            enabled = true,
            onFraction = { apply(settings.copy(alphaInfluence = it)) },
        )

        Spacer(Modifier.height(12.dp))
        PressureResponsePreview(settings)
        Spacer(Modifier.height(8.dp))
        Text(
            "Светлое нажатие: размер ${(settings.radiusFactor(0.25f) * 100f).toInt()}%, " +
                "непрозрачность ${(settings.opacityFactor(0.25f) * 100f).toInt()}% · " +
                "сильное: ${(settings.radiusFactor(1f) * 100f).toInt()}% / ${(settings.opacityFactor(1f) * 100f).toInt()}%",
            fontSize = 10.sp,
            color = StudioPalette.TextDim,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Подсказка: если нажим «прыгает», включите стабилизатор в Brush Lab (Smoothing) — " +
                "он сглаживает и давление, и траекторию.",
            fontSize = 10.sp,
            color = StudioPalette.TextDisabled,
        )
    }
}

/** Живой предпросмотр: три мазка с давлением 20 / 50 / 90 % по текущим настройкам. */
@Composable
private fun PressureResponsePreview(settings: PressureSettings) {
    Box(
        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(4.dp)).background(Color.White),
    ) {
        Canvas(Modifier.fillMaxWidth().height(96.dp).padding(8.dp)) {
            val ink = Color(0xFF101820)
            val radius = max(4f, size.height * 0.16f)
            val width = size.width / 3f
            for (i in 0 until 3) {
                val pressure = listOf(0.2f, 0.5f, 0.9f)[i]
                val r = radius * settings.radiusFactor(pressure)
                val alpha = settings.opacityFactor(pressure).coerceIn(0.02f, 1f)
                val cx = width * (i + 0.5f)
                drawCircle(ink.copy(alpha = alpha), r, Offset(cx, size.height * 0.5f))
                // «Тень» показывает полный размер кисти, чтобы видеть влияние нажима.
                drawCircle(
                    Color(0x22000000),
                    radius,
                    Offset(cx, size.height * 0.5f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1f),
                )
            }
        }
    }
}
