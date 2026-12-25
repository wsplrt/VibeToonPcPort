package com.vibetoon.desktop.theme

import androidx.compose.material.Colors
import androidx.compose.material.darkColors
import androidx.compose.ui.graphics.Color

/** All Material color roles derive directly from the vendored KDE .colors file. */
internal object CatppuccinTheme {
    private val tokens by lazy { KdeColors.loadResource() }
    private fun color(section: String, key: String): Color {
        val c = tokens.rgb(section, key)
        return Color(c.red, c.green, c.blue)
    }
    val colors: Colors by lazy {
        val accent = color("Colors:Selection", "BackgroundNormal")
        val onAccent = color("Colors:Selection", "ForegroundNormal")
        val window = color("Colors:Window", "BackgroundNormal")
        val text = color("Colors:Window", "ForegroundNormal")
        val button = color("Colors:Button", "BackgroundNormal")
        val buttonText = color("Colors:Button", "ForegroundNormal")
        val hover = color("Colors:Button", "DecorationHover")
        val error = color("Colors:Window", "ForegroundNegative")
        darkColors(primary = accent, primaryVariant = hover, secondary = accent, secondaryVariant = hover,
            background = window, surface = button, error = error,
            onPrimary = onAccent, onSecondary = onAccent, onBackground = text, onSurface = buttonText, onError = onAccent)
    }
}
