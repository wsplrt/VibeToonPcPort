package com.vibetoon.desktop

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.vibetoon.desktop.theme.StudioPalette
import kotlinx.coroutines.delay

/**
 * Параметры появления выпадающих меню.
 *
 * Меню открывалось «рывком»: попап появлялся кадром целиком, а первый кадр ещё и стоил
 * создания слоя попапа и раскладки текста. Теперь у появления короткая анимация (fade +
 * scale + слабый сдвиг вниз), а первый кадр уже почти непрозрачный — иначе на старте
 * просвечивал бы фон окна под попапом.
 *
 * Числа держатся здесь, а не в composable: их проверяет `MenuAnimationPolicyTest`, иначе
 * «плавно» незаметно превращается в 400 мс или в полностью прозрачный первый кадр.
 */
internal object MenuAnimationPolicy {
    /** Длительность появления, мс. 110–150 мс — заметно глазу, но без ощущения задержки. */
    const val OPEN_MILLIS: Int = 120

    /** Начальная прозрачность: не 0, иначе первый кадр — «дырка» в окне. */
    const val INITIAL_ALPHA: Float = 0.78f

    /** Начальный масштаб: лёгкий рост вместо мгновенного «хлопка». */
    const val INITIAL_SCALE: Float = 0.96f

    /** Сдвиг содержимого вниз в начале появления, dp. */
    const val SLIDE_DP: Float = 6f

    /** Допустимый диапазон длительности появления. */
    val SMOOTH_MILLIS: IntRange = 110..150

    /** Спецификация анимации появления для fade/scale/slide. */
    fun <T> spec(): FiniteAnimationSpec<T> = tween(durationMillis = OPEN_MILLIS, easing = FastOutSlowInEasing)

    /** Длительность в допустимом диапазоне «плавно, но без лага». */
    fun isSmooth(millis: Int = OPEN_MILLIS): Boolean = millis in SMOOTH_MILLIS

    /** Первый кадр виден (не полностью прозрачный) — белого/пустого кадра на старте нет. */
    fun firstFrameVisible(alpha: Float = INITIAL_ALPHA): Boolean = alpha >= 0.6f && alpha < 1.0f

    /** Масштаб растёт (а не прыгает с 0) и остаётся близким к 1. */
    fun scaleIsSubtle(scale: Float = INITIAL_SCALE): Boolean = scale in 0.9f..0.99f
}

/** Почему прогрев попапа выполняется или пропускается. */
internal enum class PopupWarmupMode {
    /** Прогреваем: обычный запуск студии. */
    WARM,

    /** Smoke-прогон: лишнее окно попапа мешало бы проверкам кадров. */
    SKIP_SMOKE,

    /** Треугольный диагностический хост: попапов нет. */
    SKIP_TRIANGLE,

    /** Уже прогрето в этом запуске. */
    SKIP_ALREADY_WARMED,
}

/**
 * Решение о прогреве контейнера попапа.
 *
 * Первое открытие меню платило за создание слоя попапа и раскладку текста: меню появлялось
 * на кадр позже нажатия. Прогрев показывает пустой попап за пределами экрана на старте, чтобы
 * слой уже существовал. В smoke-прогонах окно попапа могло попасть в проверки кадров, поэтому
 * там прогрев выключен.
 */
internal object PopupWarmupPlan {
    fun decide(smoke: Boolean, triangle: Boolean, alreadyWarmed: Boolean): PopupWarmupMode = when {
        alreadyWarmed -> PopupWarmupMode.SKIP_ALREADY_WARMED
        smoke -> PopupWarmupMode.SKIP_SMOKE
        triangle -> PopupWarmupMode.SKIP_TRIANGLE
        else -> PopupWarmupMode.WARM
    }

    fun shouldWarm(smoke: Boolean, triangle: Boolean, alreadyWarmed: Boolean): Boolean =
        decide(smoke, triangle, alreadyWarmed) == PopupWarmupMode.WARM

    /**
     * Сколько держим прогревочный попап живым, мс.
     *
     * Достаточно, чтобы Compose создал слой попапа и нарисовал первый кадр, но мало, чтобы
     * пользователь вообще успел что-то заметить на старте.
     */
    const val WARMUP_LIFETIME_MILLIS: Long = 300L
}

/**
 * Один пустой попап за пределами экрана на старте.
 *
 * Это не «костыль вместо анимации», а нагрев пути создания попапа: слой окна (в режиме
 * `compose.layers.type=WINDOW` попап — отдельное окно), шрифтовой кэш и раскладка контейнера
 * создаются один раз здесь, а не на первом нажатии кнопки меню.
 */
@Composable
internal fun StudioPopupWarmup(smoke: Boolean, triangle: Boolean) {
    var warmed by remember { mutableStateOf(false) }
    if (!PopupWarmupPlan.shouldWarm(smoke, triangle, warmed)) return
    Popup(
        alignment = Alignment.TopStart,
        // За верхним левым углом родителя: окно создаётся, но ничего не перекрывает.
        offset = IntOffset(-8, -8),
        properties = PopupProperties(
            focusable = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = false,
        ),
    ) {
        // 1×1 dp цвета панели: даже если прогрев попадёт в кадр, это не белая точка.
        Box(Modifier.size(1.dp).background(StudioPalette.PanelRaised))
        LaunchedEffect(Unit) {
            delay(PopupWarmupPlan.WARMUP_LIFETIME_MILLIS)
            warmed = true
        }
    }
}
