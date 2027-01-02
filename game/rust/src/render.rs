//! Сборка per-instance буферов для WebGL2 (instanced quads).
//!
//! Формат инстанса — 10 f32:
//!   [0] x      мир
//!   [1] y      мир
//!   [2] hw     полуширина (мировые единицы)
//!   [3] hh     полувысота
//!   [4] rot    поворот, радианы
//!   [5..9] rgba цвет (a — прозрачность; premultiplied считается в шейдере)
//!   [9] shape  0 box, 1 circle, 2 glow(radial), 3 triangle, 4 ring, 5 bar
//!
//! Два прохода: `solid` (обычный alpha-blend) и `glow` (аддитивный).

pub const INST_STRIDE: usize = 10;

pub const SH_BOX: f32 = 0.0;
pub const SH_CIRCLE: f32 = 1.0;
pub const SH_GLOW: f32 = 2.0;
pub const SH_TRI: f32 = 3.0;
pub const SH_RING: f32 = 4.0;

pub struct RenderBuf {
    pub solid: Vec<f32>,
    pub glow: Vec<f32>,
}

impl RenderBuf {
    pub fn new() -> Self {
        Self {
            solid: Vec::with_capacity(1 << 19),
            glow: Vec::with_capacity(1 << 17),
        }
    }
}

impl Default for RenderBuf {
    fn default() -> Self {
        Self::new()
    }
}

#[allow(clippy::too_many_arguments)]
#[inline]
pub fn push(
    buf: &mut Vec<f32>,
    x: f32,
    y: f32,
    hw: f32,
    hh: f32,
    rot: f32,
    r: f32,
    g: f32,
    b: f32,
    a: f32,
    shape: f32,
) {
    buf.push(x);
    buf.push(y);
    buf.push(hw);
    buf.push(hh);
    buf.push(rot);
    buf.push(r);
    buf.push(g);
    buf.push(b);
    buf.push(a);
    buf.push(shape);
}

/// Круг/квадрат одинакового размера (самый частый случай).
#[allow(clippy::too_many_arguments)]
#[inline]
pub fn dot(
    buf: &mut Vec<f32>,
    x: f32,
    y: f32,
    r0: f32,
    rot: f32,
    r: f32,
    g: f32,
    b: f32,
    a: f32,
    shape: f32,
) {
    push(buf, x, y, r0, r0, rot, r, g, b, a, shape);
}

/// Отрезок (луч, струя крови, след) как растянутый повёрнутый прямоугольник.
#[allow(clippy::too_many_arguments)]
#[inline]
pub fn seg(
    buf: &mut Vec<f32>,
    x0: f32,
    y0: f32,
    x1: f32,
    y1: f32,
    thick: f32,
    r: f32,
    g: f32,
    b: f32,
    a: f32,
) {
    let dx = x1 - x0;
    let dy = y1 - y0;
    let len = (dx * dx + dy * dy).sqrt();
    if len < 0.0001 {
        return;
    }
    push(
        buf,
        (x0 + x1) * 0.5,
        (y0 + y1) * 0.5,
        len * 0.5,
        thick,
        dy.atan2(dx),
        r,
        g,
        b,
        a,
        SH_BOX,
    );
}
