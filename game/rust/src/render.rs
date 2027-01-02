//! 3D-сторона ядра: камера (матрица view-projection), буферы инстансов
//! моделей, билборды частиц, наземные декали/тени.
//!
//! Всё, что нужно хосту: матрица VP (16 f32), списки инстансов по моделям,
//! билборды и декали. Никакой математики в JS — только загрузка и draw.

use crate::mesh::MODEL_COUNT;

/// Инстанс модели (11 f32): pos(3), yaw, scale, phase, amp, rgba(4)
pub const INST_STRIDE: usize = 11;
/// Билборд (10 f32): pos(3), size, rot, tile, rgba(4)
pub const BIL_STRIDE: usize = 10;
/// Наземный квад (9 f32): x, z, size, rot, tile, r, g, b, a
pub const DECAL_STRIDE: usize = 9;

pub struct Cam {
    pub eye: [f32; 3],
    pub target: [f32; 3],
    pub fov_y: f32,
    pub vw: f32,
    pub vh: f32,
    pub near: f32,
    pub far: f32,
    pub vp: [f32; 16],
}

impl Cam {
    pub fn new() -> Self {
        Cam {
            eye: [0.0, 1200.0, 800.0],
            target: [0.0, 0.0, 0.0],
            fov_y: 42.0f32.to_radians(),
            vw: 1280.0,
            vh: 720.0,
            near: 4.0,
            far: 9000.0,
            vp: [0.0; 16],
        }
    }

    pub fn update(&mut self) {
        self.vp = mul(&self.proj(), &self.view());
    }

    fn view(&self) -> [f32; 16] {
        let f = norm(sub(self.target, self.eye));
        let up = [0.0, 1.0, 0.0];
        let s = norm(cross(f, up));
        let u = cross(s, f);
        let e = self.eye;
        [
            s[0],
            u[0],
            -f[0],
            0.0,
            s[1],
            u[1],
            -f[1],
            0.0,
            s[2],
            u[2],
            -f[2],
            0.0,
            -dot(s, e),
            -dot(u, e),
            dot(f, e),
            1.0,
        ]
    }

    fn proj(&self) -> [f32; 16] {
        let aspect = (self.vw / self.vh).max(0.0001);
        let f = 1.0 / (self.fov_y * 0.5).tan();
        let (n, fa) = (self.near, self.far);
        [
            f / aspect,
            0.0,
            0.0,
            0.0,
            0.0,
            f,
            0.0,
            0.0,
            0.0,
            0.0,
            (fa + n) / (n - fa),
            -1.0,
            0.0,
            0.0,
            2.0 * fa * n / (n - fa),
            0.0,
        ]
    }

    /// Горизонтальное направление луча мыши (нормированное на плоскости XZ).
    /// Нужно, когда курсор почти в ногах героя и точка попадания вырождается.
    pub fn ray_xz(&self, mx: f32, my: f32) -> Option<(f32, f32)> {
        let f = norm(sub(self.target, self.eye));
        let up = [0.0, 1.0, 0.0];
        let r = norm(cross(f, up));
        let u = cross(r, f);
        let t = (self.fov_y * 0.5).tan();
        let aspect = self.vw / self.vh;
        let nx = (mx / (self.vw * 0.5)) * t * aspect;
        let ny = -(my / (self.vh * 0.5)) * t;
        let dx = f[0] + r[0] * nx + u[0] * ny;
        let dz = f[2] + r[2] * nx + u[2] * ny;
        let l = (dx * dx + dz * dz).sqrt();
        if l < 0.08 {
            return None;
        }
        Some((dx / l, dz / l))
    }

    /// Точка на земле (y=0) под пикселем мыши (смещение от центра экрана).
    pub fn ground_hit(&self, mx: f32, my: f32) -> (f32, f32) {
        let f = norm(sub(self.target, self.eye));
        let up = [0.0, 1.0, 0.0];
        let r = norm(cross(f, up));
        let u = cross(r, f);
        let t = (self.fov_y * 0.5).tan();
        let aspect = self.vw / self.vh;
        let nx = (mx / (self.vw * 0.5)) * t * aspect;
        let ny = -(my / (self.vh * 0.5)) * t;
        let dir = norm([
            f[0] + r[0] * nx + u[0] * ny,
            f[1] + r[1] * nx + u[1] * ny,
            f[2] + r[2] * nx + u[2] * ny,
        ]);
        if dir[1].abs() < 0.0001 {
            return (self.target[0], self.target[2]);
        }
        let s = -self.eye[1] / dir[1];
        (self.eye[0] + dir[0] * s, self.eye[2] + dir[2] * s)
    }
}

impl Default for Cam {
    fn default() -> Self {
        Self::new()
    }
}

#[inline]
fn sub(a: [f32; 3], b: [f32; 3]) -> [f32; 3] {
    [a[0] - b[0], a[1] - b[1], a[2] - b[2]]
}
#[inline]
fn dot(a: [f32; 3], b: [f32; 3]) -> f32 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}
#[inline]
fn cross(a: [f32; 3], b: [f32; 3]) -> [f32; 3] {
    [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]
}
#[inline]
fn norm(a: [f32; 3]) -> [f32; 3] {
    let l = dot(a, a).sqrt().max(0.000001);
    [a[0] / l, a[1] / l, a[2] / l]
}

/// column-major: o = a * b
fn mul(a: &[f32; 16], b: &[f32; 16]) -> [f32; 16] {
    let mut o = [0.0f32; 16];
    for c in 0..4 {
        for r in 0..4 {
            let mut s = 0.0;
            for k in 0..4 {
                s += a[k * 4 + r] * b[c * 4 + k];
            }
            o[c * 4 + r] = s;
        }
    }
    o
}

pub struct RenderBuf {
    /// инстансы по моделям
    pub inst: Vec<Vec<f32>>,
    /// билборды с обычным блендингом (кровь, гибсы, дым)
    pub bil: Vec<f32>,
    /// билборды с аддитивным блендингом (искры, вспышки, снаряды)
    pub glow: Vec<f32>,
    /// наземные квады: лужи крови + тени
    pub decal: Vec<f32>,
}

impl RenderBuf {
    pub fn new() -> Self {
        let mut inst = Vec::with_capacity(MODEL_COUNT);
        for _ in 0..MODEL_COUNT {
            inst.push(Vec::with_capacity(4096));
        }
        RenderBuf {
            inst,
            bil: Vec::with_capacity(1 << 15),
            glow: Vec::with_capacity(1 << 14),
            decal: Vec::with_capacity(1 << 14),
        }
    }

    pub fn clear(&mut self) {
        for v in self.inst.iter_mut() {
            v.clear();
        }
        self.bil.clear();
        self.glow.clear();
        self.decal.clear();
    }
}

impl Default for RenderBuf {
    fn default() -> Self {
        Self::new()
    }
}

#[allow(clippy::too_many_arguments)]
#[inline]
pub fn push_inst(
    buf: &mut Vec<f32>,
    x: f32,
    y: f32,
    z: f32,
    yaw: f32,
    scale: f32,
    phase: f32,
    amp: f32,
    r: f32,
    g: f32,
    b: f32,
    a: f32,
) {
    buf.extend_from_slice(&[x, y, z, yaw, scale, phase, amp, r, g, b, a]);
}

#[allow(clippy::too_many_arguments)]
#[inline]
pub fn push_bil(
    buf: &mut Vec<f32>,
    x: f32,
    y: f32,
    z: f32,
    size: f32,
    rot: f32,
    tile: f32,
    r: f32,
    g: f32,
    b: f32,
    a: f32,
) {
    buf.extend_from_slice(&[x, y, z, size, rot, tile, r, g, b, a]);
}

#[allow(clippy::too_many_arguments)]
#[inline]
pub fn push_decal(
    buf: &mut Vec<f32>,
    x: f32,
    z: f32,
    size: f32,
    rot: f32,
    tile: f32,
    r: f32,
    g: f32,
    b: f32,
    a: f32,
) {
    buf.extend_from_slice(&[x, z, size, rot, tile, r, g, b, a]);
}

#[cfg(test)]
mod tests {
    use super::Cam;
    fn setup() -> Cam {
        let mut c = Cam::new();
        c.vw = 1600.0;
        c.vh = 900.0;
        c.eye = [96.0, 1300.0, 900.0];
        c.target = [0.0, 30.0, 0.0];
        c.update();
        c
    }

    fn project(c: &Cam, p: [f32; 3]) -> (f32, f32) {
        let vp = c.vp;
        let cx = vp[0] * p[0] + vp[4] * p[1] + vp[8] * p[2] + vp[12];
        let cy = vp[1] * p[0] + vp[5] * p[1] + vp[9] * p[2] + vp[13];
        let cw = vp[3] * p[0] + vp[7] * p[1] + vp[11] * p[2] + vp[15];
        ((cx / cw) * c.vw * 0.5, -(cy / cw) * c.vh * 0.5)
    }

    #[test]
    fn center_hits_target() {
        let c = setup();
        // камера целится в грудь (y=30), поэтому луч центра уходит чуть дальше цели
        let (x, z) = c.ground_hit(0.0, 0.0);
        assert!(x.abs() < 20.0 && z.abs() < 60.0, "центр попал в {x},{z}");
    }

    #[test]
    fn mouse_ray_inverts_projection() {
        let c = setup();
        for &(wx, wz) in &[
            (-400.0f32, 200.0f32),
            (500.0, -300.0),
            (0.0, 900.0),
            (-900.0, -700.0),
        ] {
            let (mx, my) = project(&c, [wx, 0.0, wz]);
            let (hx, hz) = c.ground_hit(mx, my);
            assert!(
                (hx - wx).abs() < 4.0 && (hz - wz).abs() < 4.0,
                "точка {wx},{wz} → пиксель {mx},{my} → земля {hx},{hz}"
            );
        }
    }

    #[test]
    fn screen_right_is_plus_x() {
        let c = setup();
        let (x0, _) = c.ground_hit(0.0, 0.0);
        let (x1, _) = c.ground_hit(300.0, 0.0);
        assert!(x1 > x0 + 100.0, "вправо по экрану = +X: {x0} → {x1}");
    }

    #[test]
    fn screen_down_is_closer_to_camera() {
        let c = setup();
        let (_, z0) = c.ground_hit(0.0, 0.0);
        let (_, z1) = c.ground_hit(0.0, 250.0);
        assert!(
            z1 > z0 + 80.0,
            "низ экрана = ближе к камере (+Z): {z0} → {z1}"
        );
    }
}
