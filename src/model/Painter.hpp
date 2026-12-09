// VibeToon — кисти, ластик, заливка, пипетка.
// Работают как по пиксельному слою, так и по маске активного слоя.
#pragma once

#include "model/Document.hpp"

namespace vibetoon {

struct BrushSettings {
    float radius = 18.0f;    // в пикселях документа
    float hardness = 0.6f;   // 0..1: 0 — мягкий край, 1 — жёсткий
    float opacity = 0.85f;   // непрозрачность мазка 0..1
    Color color = Color::Rgb(220, 226, 232);
    bool erase = false;      // ластик
    bool paintMask = false;  // рисовать в маску активного слоя
};

struct BrushTarget {
    Layer* layer = nullptr;
    bool paintMask = false;
    bool erase = false;
};

// Один «оттиск» кисти. Возвращает false, если слой/маска недоступны.
bool paintDab(Layer& layer, float cx, float cy, const BrushSettings& settings);

// Мазок между двумя точками с шагом, зависящим от радиуса.
void paintStroke(Layer& layer, float x0, float y0, float x1, float y1, const BrushSettings& settings);

// Заливка области с допуском (0..1). borderMask ограничивает область (например, маской).
void floodFill(Layer& layer, int x, int y, Color color, float tolerance, bool paintMask);

// Цвет со сведённого изображения активного кадра.
Color pickColor(const Document& document, int x, int y);

}  // namespace vibetoon
