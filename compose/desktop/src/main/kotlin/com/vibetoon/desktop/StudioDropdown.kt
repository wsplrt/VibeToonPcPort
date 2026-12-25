package com.vibetoon.desktop

import com.vibetoon.desktop.theme.StudioPalette
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

/**
 * Выпадающее меню студии вместо Material `DropdownMenu`.
 *
 * Причина замены — падение при открытии меню с
 * `Asking for intrinsic measurements of SubcomposeLayout layouts is not supported`:
 * `DropdownMenuContent` в Material измеряет содержимое через `Modifier.width(IntrinsicSize.Max)`,
 * то есть запрашивает intrinsic-ширину у каждого ребёнка. Любой ребёнок-`SubcomposeLayout`
 * (попап, слайдер, ленивый список, `BoxWithConstraints`, тултип) на такой запрос бросает
 * исключение. Здесь ширина задаётся явно ([width]), высота ограничивается [maxHeight],
 * поэтому intrinsic-запросов в дереве меню нет вообще.
 *
 * Меню рисуется в `Popup`: при `-Dcompose.layers.type=WINDOW` (ставится в `main`) это отдельное
 * окно, которое всегда выше нативного D3D11-холста в `SwingPanel`.
 */
@Composable
internal fun StudioDropdown(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    width: Dp = 236.dp,
    maxHeight: Dp = 440.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!expanded) return
    // Закрыться, если окно приложения потеряло фокус (переключение в другое приложение):
    // попап — отдельное окно и сам по себе поверх чужого приложения остаётся.
    val epoch = StudioPopups.epoch
    val epochAtOpen = remember(expanded) { epoch }
    LaunchedEffect(epoch) { if (epoch != epochAtOpen) onDismissRequest() }
    // Появление: первый кадр рисуется сразу (подложка непрозрачная), содержимое мягко
    // проявляется и чуть подрастает. `MutableTransitionState(false)` + targetState=true —
    // анимация стартует на первой композиции попапа, без лишнего перезапуска.
    val appear = remember { MutableTransitionState(false).apply { targetState = true } }
    val slidePx = with(LocalDensity.current) { MenuAnimationPolicy.SLIDE_DP.dp.roundToPx() }
    Popup(
        alignment = Alignment.TopStart,
        offset = IntOffset(0, 26),
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        // Плотная подложка лежит ВНЕ анимации: окно попапа в режиме `WINDOW` — отдельное
        // нативное окно, и если анимировать прозрачность всего панельного прямоугольника,
        // первый кадр просвечивал бы его фоном (белым по умолчанию AWT).
        Box(Modifier.clip(RoundedCornerShape(4.dp)).background(StudioPalette.PanelRaised)) {
            AnimatedVisibility(
                visibleState = appear,
                enter = fadeIn(
                    animationSpec = MenuAnimationPolicy.spec(),
                    initialAlpha = MenuAnimationPolicy.INITIAL_ALPHA,
                ) + scaleIn(
                    animationSpec = MenuAnimationPolicy.spec(),
                    initialScale = MenuAnimationPolicy.INITIAL_SCALE,
                    // Рост «от кнопки»: меню раскрывается сверху, где нажат заголовок.
                    transformOrigin = TransformOrigin(0.5f, 0f),
                ) + slideInVertically(animationSpec = MenuAnimationPolicy.spec()) { -slidePx },
            ) {
                Column(
                    Modifier
                        .width(width)
                        .heightIn(max = maxHeight)
                        .clip(RoundedCornerShape(4.dp))
                        .background(StudioPalette.PanelRaised)
                        .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(4.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        // Esc закрывает меню, даже если фокус ушёл на пункт списка:
                        // раньше полагались только на встроенный dismiss попапа.
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                                onDismissRequest()
                                true
                            } else {
                                false
                            }
                        },
                    content = content,
                )
            }
        }
    }
}

/** Пункт меню: название, подсказка шортката справа, недоступность через [enabled]. */
@Composable
internal fun StudioDropdownItem(
    label: String,
    shortcut: String = "",
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(3.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Normal,
            color = if (enabled) StudioPalette.Text else StudioPalette.TextDisabled,
        )
        if (shortcut.isNotEmpty()) {
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(16.dp))
            Text(shortcut, fontSize = 11.sp, color = StudioPalette.TextDim)
        }
    }
}

/** Заголовок секции внутри меню. */
@Composable
internal fun StudioDropdownCaption(text: String) {
    Text(text, fontSize = 10.sp, color = StudioPalette.TextDisabled, modifier = Modifier.padding(vertical = 2.dp))
}
