package com.vibetoon.desktop.theme

import androidx.compose.material.Colors
import androidx.compose.material.darkColors
import androidx.compose.ui.graphics.Color

/**
 * Neutral dark-graphite studio chrome (matching the approved reference mock-ups).
 *
 * The vendored KDE/Catppuccin scheme remains the source of truth for the native AWT preview
 * surface (`KdeColors`); the Compose shell is intentionally a desaturated graphite workspace so
 * artwork colour is judged against neutral greys instead of a tinted window background.
 */
internal object StudioPalette {
    val Window = Color(0xFF282828)
    val Surface = Color(0xFF2B2B2B)
    val Panel = Color(0xFF313131)
    val PanelRaised = Color(0xFF383838)
    val Sunken = Color(0xFF1E1E1E)
    val CanvasBackdrop = Color(0xFF232323)
    val Border = Color(0xFF1A1A1A)
    val BorderSoft = Color(0xFF3F3F3F)
    val Divider = Color(0xFF202020)

    val Accent = Color(0xFF4A6984)      // steel blue: sliders, selection, focus
    val AccentHover = Color(0xFF5A7C99)
    val AccentSoft = Color(0xFF3A5166)
    val AccentCel = Color(0xFF6CB4C8)   // timeline active cel / frame pill
    val AccentCelSoft = Color(0xFF3A545C) // selected timeline track header

    val Text = Color(0xFFDCDCDC)
    val TextDim = Color(0xFF9A9A9A)
    val TextDisabled = Color(0xFF666666)
    val TextOnAccent = Color(0xFFF3F3F3)

    val CheckerLight = Color(0xFFBFBFBF)
    val CheckerDark = Color(0xFF969696)
    val Danger = Color(0xFFD06A6A)
}

/** Material roles derived from the graphite palette (never from a tinted colour scheme). */
internal object StudioTheme {
    val colors: Colors = darkColors(
        primary = StudioPalette.Accent,
        primaryVariant = StudioPalette.AccentSoft,
        secondary = StudioPalette.AccentCel,
        secondaryVariant = StudioPalette.AccentCel,
        background = StudioPalette.Window,
        surface = StudioPalette.Panel,
        error = StudioPalette.Danger,
        onPrimary = StudioPalette.TextOnAccent,
        onSecondary = StudioPalette.Sunken,
        onBackground = StudioPalette.Text,
        onSurface = StudioPalette.Text,
        onError = StudioPalette.TextOnAccent,
    )
}
