//! Процедурные 3D-меши в стиле low-poly (Megabonk): чанковые тела из
//! трапеций/сфер с UV из общего атласа и каналами анимации конечностей.
//!
//! Формат вершины (10 f32):
//!   pos(3), normal(3), uv(2), anim(2)
//!   anim.x — сторона качания: +1 / -1 (0 — статика)
//!   anim.y — высота шарнира, вокруг которого качается конечность
//!
//! Оси: +X — вперёд (куда смотрит модель), +Y — вверх, +Z — вправо.

pub const VSTRIDE: usize = 10;

pub const T_SKIN: u8 = 0;
pub const T_CLOTH_RED: u8 = 1;
pub const T_METAL: u8 = 2;
pub const T_BONE: u8 = 3;
pub const T_FLESH: u8 = 4;
pub const T_EYE: u8 = 5;
pub const T_DIRT: u8 = 6;
pub const T_BLOOD: u8 = 7;
pub const T_WOOD: u8 = 8;
pub const T_CLOTH_DARK: u8 = 9;
pub const T_ORGAN: u8 = 10;
pub const T_STONE: u8 = 11;
pub const T_GOLD: u8 = 12;
pub const T_RUST: u8 = 13;
pub const T_GORE: u8 = 14;
pub const T_GLOW: u8 = 15;

// ─────────────────────────── модели ───────────────────────────

pub const M_PLAYER_GUN: usize = 0;
pub const M_PLAYER_MELEE: usize = 1;
pub const M_PLAYER_CANNON: usize = 2;
pub const M_RUNNER: usize = 3;
pub const M_SWARM: usize = 4;
pub const M_BRUTE: usize = 5;
pub const M_SPIT: usize = 6;
pub const M_CHARGE: usize = 7;
pub const M_BOSS: usize = 8;
pub const M_ROCK: usize = 9;
pub const M_PICK_HEALTH: usize = 10;
pub const M_PICK_RAGE: usize = 11;
pub const MODEL_COUNT: usize = 12;

pub struct Mesh {
    pub verts: Vec<f32>,
    pub idx: Vec<u16>,
}

impl Mesh {
    pub fn new() -> Self {
        Mesh {
            verts: Vec::new(),
            idx: Vec::new(),
        }
    }
    #[inline]
    pub fn tri_count(&self) -> usize {
        self.idx.len() / 3
    }
}

impl Default for Mesh {
    fn default() -> Self {
        Self::new()
    }
}

/// UV-прямоугольник тайла атласа (4×4).
#[inline]
pub fn tile_rect(t: u8) -> [f32; 4] {
    let c = (t % 4) as f32;
    let r = (t / 4) as f32;
    let s = 0.25;
    let inset = 0.0022;
    [
        c * s + inset,
        r * s + inset,
        (c + 1.0) * s - inset,
        (r + 1.0) * s - inset,
    ]
}

pub struct Builder {
    pub m: Mesh,
}

impl Builder {
    pub fn new() -> Self {
        Builder { m: Mesh::new() }
    }

    #[inline]
    fn vert(&mut self, p: [f32; 3], n: [f32; 3], uv: [f32; 2], a: [f32; 2]) {
        self.m
            .verts
            .extend_from_slice(&[p[0], p[1], p[2], n[0], n[1], n[2], uv[0], uv[1], a[0], a[1]]);
    }

    fn quad(&mut self, p: [[f32; 3]; 4], n: [f32; 3], t: u8, a: [f32; 2]) {
        let r = tile_rect(t);
        let base = (self.m.verts.len() / VSTRIDE) as u16;
        // uv: (0,0) top-left тайла в терминах сгенерированного атласа
        let uvs = [[r[0], r[3]], [r[2], r[3]], [r[2], r[1]], [r[0], r[1]]];
        for i in 0..4 {
            self.vert(p[i], n, uvs[i], a);
        }
        self.m
            .idx
            .extend_from_slice(&[base, base + 1, base + 2, base, base + 2, base + 3]);
    }

    /// Ось-выровненный (в локальных осях) параллелепипед: центр + полуразмеры.
    pub fn boxx(&mut self, c: [f32; 3], h: [f32; 3], t: u8, a: [f32; 2]) {
        let (x0, x1) = (c[0] - h[0], c[0] + h[0]);
        let (y0, y1) = (c[1] - h[1], c[1] + h[1]);
        let (z0, z1) = (c[2] - h[2], c[2] + h[2]);
        // +X
        self.quad(
            [[x1, y0, z1], [x1, y0, z0], [x1, y1, z0], [x1, y1, z1]],
            [1.0, 0.0, 0.0],
            t,
            a,
        );
        // -X
        self.quad(
            [[x0, y0, z0], [x0, y0, z1], [x0, y1, z1], [x0, y1, z0]],
            [-1.0, 0.0, 0.0],
            t,
            a,
        );
        // +Y
        self.quad(
            [[x0, y1, z1], [x1, y1, z1], [x1, y1, z0], [x0, y1, z0]],
            [0.0, 1.0, 0.0],
            t,
            a,
        );
        // -Y
        self.quad(
            [[x0, y0, z0], [x1, y0, z0], [x1, y0, z1], [x0, y0, z1]],
            [0.0, -1.0, 0.0],
            t,
            a,
        );
        // +Z
        self.quad(
            [[x0, y0, z1], [x1, y0, z1], [x1, y1, z1], [x0, y1, z1]],
            [0.0, 0.0, 1.0],
            t,
            a,
        );
        // -Z
        self.quad(
            [[x1, y0, z0], [x0, y0, z0], [x0, y1, z0], [x1, y1, z0]],
            [0.0, 0.0, -1.0],
            t,
            a,
        );
    }

    /// Усечённая пирамида (тело, нога, шея): низ шире/уже верха.
    pub fn taper(&mut self, c: [f32; 3], bot: [f32; 2], top: [f32; 2], h: f32, t: u8, a: [f32; 2]) {
        let y0 = c[1] - h * 0.5;
        let y1 = c[1] + h * 0.5;
        let [bx, bz] = bot;
        let [tx, tz] = top;
        let cx = c[0];
        let cz = c[2];
        let mut side =
            |p0: [f32; 2], p1: [f32; 2], n0: [f32; 2], n1: [f32; 2], nx: f32, nz: f32| {
                self.quad(
                    [
                        [cx + p0[0], y0, cz + p0[1]],
                        [cx + p1[0], y0, cz + p1[1]],
                        [cx + n1[0], y1, cz + n1[1]],
                        [cx + n0[0], y1, cz + n0[1]],
                    ],
                    [nx, 0.0, nz],
                    t,
                    a,
                );
            };
        side([-bx, bz], [bx, bz], [-tx, tz], [tx, tz], 0.0, 1.0);
        side([bx, -bz], [-bx, -bz], [tx, -tz], [-tx, -tz], 0.0, -1.0);
        side([bx, bz], [bx, -bz], [tx, tz], [tx, -tz], 1.0, 0.0);
        side([-bx, -bz], [-bx, bz], [-tx, -tz], [-tx, tz], -1.0, 0.0);
        // верх/низ
        self.quad(
            [
                [cx - tx, y1, cz + tz],
                [cx + tx, y1, cz + tz],
                [cx + tx, y1, cz - tz],
                [cx - tx, y1, cz - tz],
            ],
            [0.0, 1.0, 0.0],
            t,
            a,
        );
        self.quad(
            [
                [cx - bx, y0, cz - bz],
                [cx + bx, y0, cz - bz],
                [cx + bx, y0, cz + bz],
                [cx - bx, y0, cz + bz],
            ],
            [0.0, -1.0, 0.0],
            t,
            a,
        );
    }

    pub fn sphere(&mut self, c: [f32; 3], r: [f32; 3], seg: u32, ring: u32, t: u8, a: [f32; 2]) {
        let base = (self.m.verts.len() / VSTRIDE) as u16;
        let ruv = tile_rect(t);
        for i in 0..=ring {
            let v = i as f32 / ring as f32;
            let phi = v * core::f32::consts::PI;
            let (sp, cp) = phi.sin_cos();
            for j in 0..=seg {
                let u = j as f32 / seg as f32;
                let th = u * core::f32::consts::TAU;
                let (st, ct) = th.sin_cos();
                let n = [sp * ct, cp, sp * st];
                let p = [c[0] + n[0] * r[0], c[1] + n[1] * r[1], c[2] + n[2] * r[2]];
                self.vert(
                    p,
                    n,
                    [
                        ruv[0] + (ruv[2] - ruv[0]) * u,
                        ruv[1] + (ruv[3] - ruv[1]) * v,
                    ],
                    a,
                );
            }
        }
        let stride = seg + 1;
        for i in 0..ring {
            for j in 0..seg {
                let a0 = base + (i * stride + j) as u16;
                let a1 = a0 + 1;
                let b0 = a0 + stride as u16;
                let b1 = b0 + 1;
                self.m.idx.extend_from_slice(&[a0, b0, b1, a0, b1, a1]);
            }
        }
    }

    /// Конус/шип: основание в c, острие в c + (0, h, 0).
    pub fn cone(&mut self, c: [f32; 3], r: f32, h: f32, seg: u32, t: u8, a: [f32; 2]) {
        let ruv = tile_rect(t);
        let base = (self.m.verts.len() / VSTRIDE) as u16;
        for j in 0..=seg {
            let u = j as f32 / seg as f32;
            let th = u * core::f32::consts::TAU;
            let (st, ct) = th.sin_cos();
            self.vert(
                [c[0] + ct * r, c[1], c[2] + st * r],
                [ct, 0.35, st],
                [ruv[0] + (ruv[2] - ruv[0]) * u, ruv[3]],
                a,
            );
        }
        let tip = (self.m.verts.len() / VSTRIDE) as u16;
        self.vert(
            [c[0], c[1] + h, c[2]],
            [0.0, 1.0, 0.0],
            [(ruv[0] + ruv[2]) * 0.5, ruv[1]],
            a,
        );
        for j in 0..seg {
            self.m
                .idx
                .extend_from_slice(&[base + j as u16, tip, base + j as u16 + 1]);
        }
    }

    pub fn finish(mut self) -> Mesh {
        // нормали приводим к единичным (генераторы конусов/сфер дают приблизительные)
        let n = self.m.verts.len() / VSTRIDE;
        for i in 0..n {
            let o = i * VSTRIDE + 3;
            let l = (self.m.verts[o] * self.m.verts[o]
                + self.m.verts[o + 1] * self.m.verts[o + 1]
                + self.m.verts[o + 2] * self.m.verts[o + 2])
                .sqrt();
            if l > 0.000001 {
                self.m.verts[o] /= l;
                self.m.verts[o + 1] /= l;
                self.m.verts[o + 2] /= l;
            } else {
                self.m.verts[o + 1] = 1.0;
            }
        }
        self.m
    }
}

impl Default for Builder {
    fn default() -> Self {
        Self::new()
    }
}

/// Параметры гуманоида — из них собираются и герой, и враги.
struct Humanoid {
    leg_h: f32,
    leg_w: f32,
    leg_d: f32,
    leg_gap: f32,
    torso_w: f32,
    torso_h: f32,
    torso_d: f32,
    torso_top_w: f32,
    head_w: f32,
    head_h: f32,
    head_d: f32,
    arm_w: f32,
    arm_h: f32,
    arm_d: f32,
    shoulder_y: f32,
    tile_body: u8,
    tile_limb: u8,
    tile_head: u8,
    horns: u8,
    eyes: bool,
    ear_spikes: bool,
}

fn build_humanoid(p: &Humanoid) -> Builder {
    let mut b = Builder::new();
    let hip = p.leg_h;
    // ноги
    for side in [-1.0f32, 1.0] {
        let a = [side, hip];
        let z = side * (p.leg_gap * 0.5);
        b.taper(
            [0.0, hip * 0.5, z],
            [p.leg_w * 0.5, p.leg_d * 0.5],
            [p.leg_w * 0.42, p.leg_d * 0.45],
            p.leg_h,
            p.tile_limb,
            a,
        );
        // ступня
        b.boxx(
            [p.leg_w * 0.18, hip * 0.09, z],
            [p.leg_w * 0.62, hip * 0.09, p.leg_d * 0.55],
            p.tile_limb,
            a,
        );
    }
    // торс
    let torso_c = hip + p.torso_h * 0.5;
    b.taper(
        [0.0, torso_c, 0.0],
        [p.torso_w * 0.5, p.torso_d * 0.5],
        [p.torso_top_w * 0.5, p.torso_d * 0.46],
        p.torso_h,
        p.tile_body,
        [0.0, 0.0],
    );
    // плечи/таз для объёма
    b.boxx(
        [0.0, hip + 0.5, 0.0],
        [p.torso_w * 0.52, p.torso_h * 0.1, p.torso_d * 0.55],
        p.tile_body,
        [0.0, 0.0],
    );
    // руки
    for side in [-1.0f32, 1.0] {
        let a = [-side, p.shoulder_y];
        let z = side * (p.torso_d * 0.5 + p.arm_d * 0.45);
        b.taper(
            [0.0, p.shoulder_y - p.arm_h * 0.5, z],
            [p.arm_w * 0.5, p.arm_d * 0.5],
            [p.arm_w * 0.42, p.arm_d * 0.42],
            p.arm_h,
            p.tile_limb,
            a,
        );
        // кулак
        b.boxx(
            [p.arm_w * 0.15, p.shoulder_y - p.arm_h - p.arm_w * 0.3, z],
            [p.arm_w * 0.55, p.arm_w * 0.42, p.arm_d * 0.55],
            p.tile_head,
            a,
        );
    }
    // голова
    let head_c = hip + p.torso_h + p.head_h * 0.5 - p.head_h * 0.12;
    b.boxx(
        [p.head_w * 0.06, head_c, 0.0],
        [p.head_w * 0.5, p.head_h * 0.5, p.head_d * 0.5],
        p.tile_head,
        [0.0, 0.0],
    );
    // глаза
    if p.eyes {
        for side in [-1.0f32, 1.0] {
            b.boxx(
                [
                    p.head_w * 0.5 + 0.4,
                    head_c + p.head_h * 0.12,
                    side * p.head_d * 0.22,
                ],
                [p.head_w * 0.06, p.head_h * 0.13, p.head_d * 0.13],
                T_EYE,
                [0.0, 0.0],
            );
        }
    }
    // рога
    if p.horns > 0 {
        let hn = p.horns as f32 * 0.5;
        for side in [-1.0f32, 1.0] {
            b.cone(
                [0.0, head_c + p.head_h * 0.45, side * p.head_d * 0.34],
                p.head_w * 0.16 + hn * 2.0,
                p.head_h * (0.5 + hn),
                5,
                T_BONE,
                [0.0, 0.0],
            );
        }
    }
    if p.ear_spikes {
        for side in [-1.0f32, 1.0] {
            b.cone(
                [
                    -p.head_w * 0.1,
                    head_c + p.head_h * 0.3,
                    side * p.head_d * 0.42,
                ],
                p.head_w * 0.12,
                p.head_h * 0.9,
                4,
                T_BONE,
                [0.0, 0.0],
            );
        }
    }
    b
}

fn add_weapon(b: &mut Builder, kind: u8) {
    match kind {
        // автомат/миниган
        0 => {
            b.boxx([26.0, 62.0, 14.0], [20.0, 4.0, 4.0], T_METAL, [0.0, 0.0]);
            b.boxx([14.0, 60.0, 14.0], [7.0, 7.0, 5.0], T_RUST, [0.0, 0.0]);
            b.boxx([40.0, 63.0, 14.0], [8.0, 2.5, 2.5], T_METAL, [0.0, 0.0]);
        }
        // пила/тесак
        1 => {
            b.boxx([16.0, 58.0, 15.0], [6.0, 10.0, 4.0], T_WOOD, [0.0, 0.0]);
            b.taper(
                [34.0, 58.0, 15.0],
                [22.0, 2.0],
                [16.0, 2.0],
                2.0,
                T_METAL,
                [0.0, 0.0],
            );
            b.boxx([32.0, 58.0, 15.0], [16.0, 9.0, 1.6], T_METAL, [0.0, 0.0]);
        }
        // мясолуч
        _ => {
            b.boxx([26.0, 62.0, 14.0], [22.0, 6.0, 6.0], T_METAL, [0.0, 0.0]);
            b.sphere(
                [46.0, 62.0, 14.0],
                [7.0, 7.0, 7.0],
                8,
                5,
                T_GLOW,
                [0.0, 0.0],
            );
            b.boxx([20.0, 56.0, 14.0], [5.0, 8.0, 5.0], T_RUST, [0.0, 0.0]);
        }
    }
}

pub fn build_all() -> Vec<Mesh> {
    let mut out: Vec<Mesh> = Vec::with_capacity(MODEL_COUNT);

    // ── герой
    let hero = Humanoid {
        leg_h: 34.0,
        leg_w: 15.0,
        leg_d: 14.0,
        leg_gap: 20.0,
        torso_w: 30.0,
        torso_h: 34.0,
        torso_d: 22.0,
        torso_top_w: 34.0,
        head_w: 20.0,
        head_h: 19.0,
        head_d: 19.0,
        arm_w: 11.0,
        arm_h: 28.0,
        arm_d: 10.0,
        shoulder_y: 34.0 + 30.0,
        tile_body: T_CLOTH_RED,
        tile_limb: T_CLOTH_DARK,
        tile_head: T_SKIN,
        horns: 0,
        eyes: true,
        ear_spikes: false,
    };
    for (i, wk) in [0u8, 1, 2].iter().enumerate() {
        let mut b = build_humanoid(&hero);
        add_weapon(&mut b, *wk);
        out.push(b.finish());
        let _ = i;
    }

    // ── бегун: тощий, рогатый
    let runner = Humanoid {
        leg_h: 28.0,
        leg_w: 11.0,
        leg_d: 11.0,
        leg_gap: 15.0,
        torso_w: 22.0,
        torso_h: 26.0,
        torso_d: 16.0,
        torso_top_w: 25.0,
        head_w: 17.0,
        head_h: 16.0,
        head_d: 16.0,
        arm_w: 8.0,
        arm_h: 22.0,
        arm_d: 8.0,
        shoulder_y: 28.0 + 22.0,
        tile_body: T_CLOTH_DARK,
        tile_limb: T_FLESH,
        tile_head: T_SKIN,
        horns: 1,
        eyes: true,
        ear_spikes: false,
    };
    out.push(build_humanoid(&runner).finish());

    // ── рой: мелочь с большой головой
    let swarm = Humanoid {
        leg_h: 14.0,
        leg_w: 8.0,
        leg_d: 8.0,
        leg_gap: 11.0,
        torso_w: 15.0,
        torso_h: 14.0,
        torso_d: 12.0,
        torso_top_w: 17.0,
        head_w: 20.0,
        head_h: 18.0,
        head_d: 18.0,
        arm_w: 6.0,
        arm_h: 12.0,
        arm_d: 6.0,
        shoulder_y: 26.0,
        tile_body: T_ORGAN,
        tile_limb: T_SKIN,
        tile_head: T_SKIN,
        horns: 0,
        eyes: true,
        ear_spikes: true,
    };
    out.push(build_humanoid(&swarm).finish());

    // ── толстяк
    let brute = Humanoid {
        leg_h: 30.0,
        leg_w: 22.0,
        leg_d: 20.0,
        leg_gap: 30.0,
        torso_w: 56.0,
        torso_h: 62.0,
        torso_d: 44.0,
        torso_top_w: 40.0,
        head_w: 22.0,
        head_h: 20.0,
        head_d: 20.0,
        arm_w: 18.0,
        arm_h: 46.0,
        arm_d: 16.0,
        shoulder_y: 84.0,
        tile_body: T_FLESH,
        tile_limb: T_SKIN,
        tile_head: T_SKIN,
        horns: 1,
        eyes: true,
        ear_spikes: false,
    };
    out.push(build_humanoid(&brute).finish());

    // ── плювун: пузатый мешок на ножках
    {
        let mut b = Builder::new();
        let hip = 22.0;
        for side in [-1.0f32, 1.0] {
            b.taper(
                [0.0, hip * 0.5, side * 13.0],
                [9.0, 8.0],
                [7.0, 7.0],
                hip,
                T_SKIN,
                [side, hip],
            );
        }
        // брюхо-мешок
        b.sphere(
            [0.0, 58.0, 0.0],
            [30.0, 30.0, 26.0],
            10,
            7,
            T_ORGAN,
            [0.0, 0.0],
        );
        // голова-пасть
        b.sphere(
            [14.0, 74.0, 0.0],
            [17.0, 15.0, 15.0],
            8,
            6,
            T_FLESH,
            [0.0, 0.0],
        );
        b.boxx([26.0, 72.0, 0.0], [6.0, 8.0, 9.0], T_BLOOD, [0.0, 0.0]);
        for side in [-1.0f32, 1.0] {
            b.boxx([20.0, 80.0, side * 6.0], [3.0, 4.0, 4.0], T_EYE, [0.0, 0.0]);
        }
        // щупальца
        for i in 0..3 {
            let z = (i as f32 - 1.0) * 16.0;
            b.cone([-16.0, 60.0, z], 5.0, 22.0, 4, T_ORGAN, [0.0, 0.0]);
        }
        out.push(b.finish());
    }

    // ── таран: четвероногий
    {
        let mut b = Builder::new();
        let body_y = 46.0;
        b.boxx([0.0, body_y, 0.0], [34.0, 18.0, 20.0], T_FLESH, [0.0, 0.0]);
        b.boxx(
            [26.0, body_y + 6.0, 0.0],
            [14.0, 15.0, 14.0],
            T_SKIN,
            [0.0, 0.0],
        );
        // рог
        b.cone([34.0, body_y + 6.0, 0.0], 6.0, 26.0, 6, T_BONE, [0.0, 0.0]);
        for side in [-1.0f32, 1.0] {
            b.boxx(
                [24.0, body_y + 12.0, side * 7.0],
                [3.0, 4.0, 4.0],
                T_EYE,
                [0.0, 0.0],
            );
        }
        // четыре ноги
        for fx in [-1.0f32, 1.0] {
            for side in [-1.0f32, 1.0] {
                let z = side * 15.0;
                let x = fx * 22.0;
                let a = [if fx * side > 0.0 { 1.0 } else { -1.0 }, body_y - 8.0];
                b.taper(
                    [x, (body_y - 8.0) * 0.5, z],
                    [7.0, 6.0],
                    [5.0, 5.0],
                    body_y - 8.0,
                    T_SKIN,
                    a,
                );
            }
        }
        // хвост
        b.cone([-36.0, body_y, 0.0], 4.0, 18.0, 4, T_SKIN, [0.0, 0.0]);
        out.push(b.finish());
    }

    // ── босс: гора мяса с короной
    {
        let boss = Humanoid {
            leg_h: 70.0,
            leg_w: 44.0,
            leg_d: 40.0,
            leg_gap: 62.0,
            torso_w: 120.0,
            torso_h: 120.0,
            torso_d: 86.0,
            torso_top_w: 92.0,
            head_w: 44.0,
            head_h: 40.0,
            head_d: 40.0,
            arm_w: 34.0,
            arm_h: 96.0,
            arm_d: 30.0,
            shoulder_y: 170.0,
            tile_body: T_FLESH,
            tile_limb: T_ORGAN,
            tile_head: T_SKIN,
            horns: 2,
            eyes: true,
            ear_spikes: false,
        };
        let mut b = build_humanoid(&boss);
        // корона из шипов
        for i in 0..7 {
            let ang = i as f32 / 7.0 * core::f32::consts::TAU;
            b.cone(
                [
                    6.0 + ang.cos() * 14.0,
                    70.0 + 120.0 + 16.0,
                    ang.sin() * 16.0,
                ],
                7.0,
                34.0,
                4,
                T_BONE,
                [0.0, 0.0],
            );
        }
        // пузо-пасть
        b.sphere(
            [52.0, 108.0, 0.0],
            [22.0, 26.0, 26.0],
            9,
            6,
            T_BLOOD,
            [0.0, 0.0],
        );
        out.push(b.finish());
    }

    // ── камень арены
    {
        let mut b = Builder::new();
        b.sphere(
            [0.0, 0.0, 0.0],
            [46.0, 62.0, 46.0],
            7,
            5,
            T_STONE,
            [0.0, 0.0],
        );
        b.sphere(
            [18.0, 30.0, 14.0],
            [22.0, 24.0, 20.0],
            6,
            4,
            T_STONE,
            [0.0, 0.0],
        );
        out.push(b.finish());
    }

    // ── пикапы
    {
        let mut b = Builder::new();
        b.boxx([0.0, 18.0, 0.0], [14.0, 6.0, 6.0], T_GOLD, [0.0, 0.0]);
        b.boxx([0.0, 18.0, 0.0], [6.0, 16.0, 6.0], T_GOLD, [0.0, 0.0]);
        b.sphere([0.0, 18.0, 0.0], [7.0, 7.0, 7.0], 8, 5, T_GLOW, [0.0, 0.0]);
        out.push(b.finish());

        let mut b = Builder::new();
        for i in 0..5 {
            let a = i as f32 / 5.0 * core::f32::consts::TAU;
            b.cone(
                [a.cos() * 8.0, 10.0, a.sin() * 8.0],
                4.0,
                18.0,
                4,
                T_GOLD,
                [0.0, 0.0],
            );
        }
        b.sphere(
            [0.0, 14.0, 0.0],
            [10.0, 10.0, 10.0],
            8,
            5,
            T_GLOW,
            [0.0, 0.0],
        );
        out.push(b.finish());
    }

    debug_assert_eq!(out.len(), MODEL_COUNT);
    out
}
