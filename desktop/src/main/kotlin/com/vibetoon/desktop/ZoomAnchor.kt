package com.vibetoon.desktop

/**
 * Зум с привязкой к курсору (как в Krita): точка холста под мышью остаётся неподвижной.
 *
 * Камера отображает точку кадра в экран как `экран = центр + zoom * (точка - центр) + pan`,
 * где pan хранится в пикселях кадра. Если увеличить zoom в `f` раз, чтобы курсор остался
 * на месте, pan домножается так:
 *
 * `p1 = p0 + (1 - f) * (s - центр - p0)`.
 *
 * Функция чистая, поэтому инвариант «точка под курсором не двигается» проверяется тестом без
 * D3D11 и без окна.
 */
internal object ZoomAnchor {
    /** Смещение панорамы после зума или null, если масштаб не изменился. */
    fun panAfterZoom(
        panX: Float,
        panY: Float,
        zoom: Float,
        nextZoom: Float,
        cursorX: Double,
        cursorY: Double,
        imageWidth: Int,
        imageHeight: Int,
    ): Pair<Float, Float>? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        if (!zoom.isFinite() || !nextZoom.isFinite() || zoom <= 0f || nextZoom <= 0f) return null
        if (!cursorX.isFinite() || !cursorY.isFinite()) return null
        if (nextZoom == zoom) return null
        val ratio = nextZoom.toDouble() / zoom.toDouble()
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val newPanX = panX + (1.0 - ratio) * (cursorX - centerX - panX)
        val newPanY = panY + (1.0 - ratio) * (cursorY - centerY - panY)
        return newPanX.toFloat() to newPanY.toFloat()
    }

    /** Экранная позиция точки кадра — та же модель камеры, что у рендерера и ввода. */
    fun screenOf(
        frameX: Double,
        frameY: Double,
        zoom: Float,
        panX: Float,
        panY: Float,
        imageWidth: Int,
        imageHeight: Int,
    ): Pair<Double, Double> {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        return (centerX + zoom.toDouble() * (frameX - centerX) + panX) to
            (centerY + zoom.toDouble() * (frameY - centerY) + panY)
    }

    /** Точка кадра под экранной позицией — обратное преобразование. */
    fun frameAtScreen(
        screenX: Double,
        screenY: Double,
        zoom: Float,
        panX: Float,
        panY: Float,
        imageWidth: Int,
        imageHeight: Int,
    ): Pair<Double, Double> {
        val centerX = imageWidth * 0.5
        val centerY = imageHeight * 0.5
        val scale = if (zoom > 0f) zoom.toDouble() else 1.0
        return ((screenX - centerX - panX) / scale + centerX) to
            ((screenY - centerY - panY) / scale + centerY)
    }
}
