//! МЕГА МЕСИЛОВО — симуляция: игрок, орды врагов, оружие, кровь, кишки, декали.
//!
//! Всё в одном SoA/AoS-гибриде без единой внешней зависимости. Цель — 3000+
//! живых врагов и 60 fps: пространственная сетка, пулинг частиц, один
//! instanced-вызов на проход.

use crate::mesh::{
    self, M_BOSS, M_BRUTE, M_CHARGE, M_PICK_HEALTH, M_PICK_RAGE, M_PLAYER_CANNON, M_PLAYER_GUN,
    M_PLAYER_MELEE, M_ROCK, M_RUNNER, M_SPIT, M_SWARM, T_BLOOD, T_FLESH, T_GLOW, T_GORE,
};
use crate::render::{self, Cam, RenderBuf};
use crate::rng::Rng;

// ─────────────────────────── константы мира ───────────────────────────

pub const ARENA_R: f32 = 2400.0;
const CELL: f32 = 96.0;
const GW: usize = 52;
const GRID_TOTAL: usize = GW * GW;

const MAX_DECALS: usize = 3200;
const MAX_PARTS: usize = 9000;
const MAX_BULLETS: usize = 3600;
const MAX_PICKUPS: usize = 40;

// типы врагов
pub const K_RUNNER: u8 = 0;
pub const K_SWARM: u8 = 1;
pub const K_BRUTE: u8 = 2;
pub const K_SPIT: u8 = 3;
pub const K_CHARGE: u8 = 4;
pub const K_BOSS: u8 = 5;

// типы пуль
const B_SMALL: u8 = 0;
const B_SHOT: u8 = 1;
const B_ROCKET: u8 = 2;
const B_FLAME: u8 = 3;
const B_RAIL: u8 = 4;
const B_BFG: u8 = 5;
const B_SPIT: u8 = 10;
const B_BOSSBALL: u8 = 11;

// оружие
const W_SMG: u8 = 0;
const W_SHOTGUN: u8 = 1;
const W_MINIGUN: u8 = 2;
const W_ROCKET: u8 = 3;
const W_FLAME: u8 = 4;
const W_RAIL: u8 = 5;
const W_SAW: u8 = 6;
const W_BFG: u8 = 7;

pub struct WeaponDef {
    pub kind: u8,
    pub rate: f32, // выстрелов в секунду
    pub dmg: f32,
    pub speed: f32,
    pub spread: f32,
    pub pellets: u32,
    pub life: f32,
    pub pierce: u16,
    pub splash: f32,
    pub sradius: f32,
    pub shake: f32,
    pub knock: f32,
}

pub const WEAPON_COUNT: usize = 8;

pub static WEAPONS: [WeaponDef; WEAPON_COUNT] = [
    // 0 — МЯСОРУБКА (автомат)
    WeaponDef {
        kind: W_SMG,
        rate: 12.0,
        dmg: 11.0,
        speed: 2100.0,
        spread: 0.075,
        pellets: 1,
        life: 1.1,
        pierce: 0,
        splash: 0.0,
        sradius: 0.0,
        shake: 1.4,
        knock: 40.0,
    },
    // 1 — ДРОБОВИК
    WeaponDef {
        kind: W_SHOTGUN,
        rate: 1.75,
        dmg: 9.0,
        speed: 1850.0,
        spread: 0.30,
        pellets: 10,
        life: 0.55,
        pierce: 1,
        splash: 0.0,
        sradius: 0.0,
        shake: 9.0,
        knock: 240.0,
    },
    // 2 — МИНИГАН
    WeaponDef {
        kind: W_MINIGUN,
        rate: 26.0,
        dmg: 7.0,
        speed: 2400.0,
        spread: 0.13,
        pellets: 1,
        life: 1.0,
        pierce: 0,
        splash: 0.0,
        sradius: 0.0,
        shake: 2.2,
        knock: 25.0,
    },
    // 3 — РАКЕТНИЦА
    WeaponDef {
        kind: W_ROCKET,
        rate: 1.15,
        dmg: 70.0,
        speed: 900.0,
        spread: 0.02,
        pellets: 1,
        life: 2.0,
        pierce: 0,
        splash: 150.0,
        sradius: 190.0,
        shake: 14.0,
        knock: 180.0,
    },
    // 4 — ОГНЕМЁТ
    WeaponDef {
        kind: W_FLAME,
        rate: 32.0,
        dmg: 4.5,
        speed: 900.0,
        spread: 0.28,
        pellets: 1,
        life: 0.30,
        pierce: 3,
        splash: 0.0,
        sradius: 0.0,
        shake: 1.0,
        knock: 12.0,
    },
    // 5 — РЕЛЬСА
    WeaponDef {
        kind: W_RAIL,
        rate: 0.9,
        dmg: 175.0,
        speed: 14000.0,
        spread: 0.0,
        pellets: 1,
        life: 0.35,
        pierce: 255,
        splash: 0.0,
        sradius: 0.0,
        shake: 11.0,
        knock: 60.0,
    },
    // 6 — БЕНЗОПИЛА
    WeaponDef {
        kind: W_SAW,
        rate: 22.0,
        dmg: 26.0,
        speed: 0.0,
        spread: 0.0,
        pellets: 0,
        life: 0.0,
        pierce: 0,
        splash: 0.0,
        sradius: 0.0,
        shake: 3.0,
        knock: 90.0,
    },
    // 7 — МЯСОЛУЧ (BFG)
    WeaponDef {
        kind: W_BFG,
        rate: 0.42,
        dmg: 220.0,
        speed: 560.0,
        spread: 0.0,
        pellets: 1,
        life: 2.6,
        pierce: 255,
        splash: 260.0,
        sradius: 430.0,
        shake: 22.0,
        knock: 380.0,
    },
];

pub static WEAPON_NAMES: [&str; WEAPON_COUNT] = [
    "МЯСОРУБКА",
    "ДРОБОВИК",
    "МИНИГАН",
    "РАКЕТНИЦА",
    "ОГНЕМЁТ",
    "РЕЛЬСА",
    "БЕНЗОПИЛА",
    "МЯСОЛУЧ",
];

// ─────────────────────────── сущности ───────────────────────────

#[derive(Clone, Copy, Default)]
pub struct Enemy {
    pub x: f32,
    pub y: f32,
    pub vx: f32,
    pub vy: f32,
    pub hp: f32,
    pub max_hp: f32,
    pub kind: u8,
    pub size: f32,
    pub speed: f32,
    pub dmg: f32,
    pub atk: f32,
    pub flash: f32,
    pub phase: f32,
    pub burn: f32,
    pub stun: f32,
    pub dead: bool,
    pub elite: bool,
    pub stamp: u32,
    pub r: f32,
    pub g: f32,
    pub b: f32,
    pub spawn_t: f32,
}

#[derive(Clone, Copy, Default)]
pub struct Bullet {
    pub x: f32,
    pub y: f32,
    pub vx: f32,
    pub vy: f32,
    pub life: f32,
    pub dmg: f32,
    pub size: f32,
    pub kind: u8,
    pub pierce: u16,
    pub hostile: bool,
    pub splash: f32,
    pub sradius: f32,
    pub stamp: u32,
    pub travel: f32,
}

#[derive(Clone, Copy, Default)]
pub struct Part {
    pub x: f32,
    pub y: f32,
    pub px: f32,
    pub py: f32,
    pub vx: f32,
    pub vy: f32,
    pub life: f32,
    pub max_life: f32,
    pub size: f32,
    pub rot: f32,
    pub spin: f32,
    pub r: f32,
    pub g: f32,
    pub b: f32,
    pub tile: f32,
    pub glow: bool,
    pub drag: f32,
    /// высота над землёй и вертикальная скорость (3D-разлёт мяса)
    pub h: f32,
    pub vh: f32,
}

#[derive(Clone, Copy, Default)]
pub struct Decal {
    pub x: f32,
    pub y: f32,
    pub size: f32,
    pub rot: f32,
    pub life: f32,
    pub max_life: f32,
    pub r: f32,
    pub g: f32,
    pub b: f32,
}

#[derive(Clone, Copy, Default)]
pub struct Pickup {
    pub x: f32,
    pub y: f32,
    pub kind: u8, // 0 — аптечка, 1 — ярость
    pub life: f32,
    pub phase: f32,
}

#[derive(Clone, Copy)]
struct GoreEv {
    x: f32,
    y: f32,
    dx: f32,
    dy: f32,
    amount: f32,
    power: f32,
    r: f32,
    g: f32,
    b: f32,
}

// ─────────────────────────── мир ───────────────────────────

pub struct World {
    pub rng: Rng,
    pub time: f32,
    pub seed: u32,

    pub enemies: Vec<Enemy>,
    pub bullets: Vec<Bullet>,
    pub parts: Vec<Part>,
    pub decals: Vec<Decal>,
    pub decal_head: usize,
    pub pickups: Vec<Pickup>,

    pub rb: RenderBuf,

    gcount: Vec<u32>,
    gstart: Vec<u32>,
    gitems: Vec<u32>,
    gcur: Vec<u32>,
    scratch: Vec<u32>,
    steer: Vec<(f32, f32)>,
    gore_ev: Vec<GoreEv>,

    // игрок
    pub px: f32,
    pub py: f32,
    pub pvx: f32,
    pub pvy: f32,
    pub hp: f32,
    pub max_hp: f32,
    pub aim: f32,
    pub player_r: f32,
    pub dash_cd: f32,
    pub dash_t: f32,
    pub dash_dx: f32,
    pub dash_dy: f32,
    pub weapon: usize,
    pub fire_cd: f32,
    pub rage: f32,
    pub rage_t: f32,
    pub muzzle: f32,
    pub hurt_flash: f32,
    pub iframes: f32,
    pub boom_pending: bool,
    pub heal_pool: f32,
    pub wave_kills: u32,
    pub wave_time: f32,

    // прогресс
    pub kills: u32,
    pub score: f32,
    pub combo: u32,
    pub combot: f32,
    pub wave: u32,
    pub wave_target: u32,
    pub wave_spawned: u32,
    pub spawn_t: f32,
    pub wave_gap: f32,
    pub boss_pending: bool,
    pub gameover: bool,
    pub paused: bool,
    pub best_wave: u32,

    // камера/вид
    pub cam_x: f32,
    pub cam_y: f32,
    pub cam_h: f32,
    pub cam_d: f32,
    pub cam: Cam,
    pub vp_arr: [f32; 16],
    pub rocks: Vec<(f32, f32, f32, f32)>,
    pub meshes: Vec<mesh::Mesh>,
    pub shake: f32,
    pub vw: f32,
    pub vh: f32,
    pub cam_arr: [f32; 32],
    pub hud_arr: [f32; 32],

    pub max_enemies: usize,
    pub stamp_next: u32,
    pub sfx_left: u32,
    pub max_parts_seen: usize,
}

impl World {
    pub fn new(seed: u32) -> Self {
        let mut w = World {
            rng: Rng::new(seed as u64 * 7919 + 13),
            time: 0.0,
            seed,
            enemies: Vec::with_capacity(4096),
            bullets: Vec::with_capacity(MAX_BULLETS),
            parts: Vec::with_capacity(MAX_PARTS),
            decals: vec![Decal::default(); MAX_DECALS],
            decal_head: 0,
            pickups: Vec::with_capacity(MAX_PICKUPS),
            rb: RenderBuf::new(),
            gcount: vec![0; GRID_TOTAL],
            gstart: vec![0; GRID_TOTAL + 1],
            gitems: vec![0; 4096],
            gcur: vec![0; GRID_TOTAL],
            scratch: Vec::with_capacity(4096),
            steer: Vec::with_capacity(4096),
            gore_ev: Vec::with_capacity(1024),
            px: 0.0,
            py: 0.0,
            pvx: 0.0,
            pvy: 0.0,
            hp: 150.0,
            max_hp: 150.0,
            aim: 0.0,
            player_r: 32.0,
            dash_cd: 0.0,
            dash_t: 0.0,
            dash_dx: 0.0,
            dash_dy: 0.0,
            weapon: 0,
            fire_cd: 0.0,
            rage: 0.0,
            rage_t: 0.0,
            muzzle: 0.0,
            hurt_flash: 0.0,
            iframes: 0.0,
            boom_pending: false,
            heal_pool: 5.0,
            wave_kills: 0,
            wave_time: 0.0,
            kills: 0,
            score: 0.0,
            combo: 0,
            combot: 0.0,
            wave: 0,
            wave_target: 0,
            wave_spawned: 0,
            spawn_t: 0.0,
            wave_gap: 1.2,
            boss_pending: false,
            gameover: false,
            paused: false,
            best_wave: 1,
            cam_x: 0.0,
            cam_y: 0.0,
            cam_h: 800.0,
            cam_d: 864.0,
            cam: Cam::new(),
            vp_arr: [0.0; 16],
            rocks: Vec::new(),
            meshes: mesh::build_all(),
            shake: 0.0,
            vw: 1280.0,
            vh: 720.0,
            cam_arr: [0.0; 32],
            hud_arr: [0.0; 32],
            max_enemies: 2600,
            stamp_next: 1,
            sfx_left: 22,
            max_parts_seen: 0,
        };
        w.reset();
        w
    }

    /// Только для бенчмарка/проверок: мгновенно вывалить орду.
    pub fn dev_spawn(&mut self, n: u32) {
        for _ in 0..n {
            let k = self.pick_kind();
            self.spawn_one(k);
        }
    }

    pub fn reset(&mut self) {
        let seed = self.seed;
        self.rng = Rng::new(seed as u64 * 7919 + 13);
        self.time = 0.0;
        self.enemies.clear();
        self.bullets.clear();
        self.parts.clear();
        self.pickups.clear();
        for d in self.decals.iter_mut() {
            *d = Decal::default();
        }
        self.decal_head = 0;
        self.px = 0.0;
        self.py = 0.0;
        self.pvx = 0.0;
        self.pvy = 0.0;
        self.hp = self.max_hp;
        self.aim = 0.0;
        self.dash_cd = 0.0;
        self.dash_t = 0.0;
        self.weapon = 0;
        self.fire_cd = 0.0;
        self.rage = 0.0;
        self.rage_t = 0.0;
        self.muzzle = 0.0;
        self.hurt_flash = 0.0;
        self.iframes = 0.0;
        self.boom_pending = false;
        self.heal_pool = 5.0;
        self.wave_kills = 0;
        self.wave_time = 0.0;
        self.kills = 0;
        self.score = 0.0;
        self.combo = 0;
        self.combot = 0.0;
        self.wave = 0;
        self.wave_target = 0;
        self.wave_spawned = 0;
        self.spawn_t = 0.0;
        self.wave_gap = 1.0;
        self.boss_pending = false;
        self.gameover = false;
        self.paused = false;
        self.shake = 0.0;
        self.cam_x = 0.0;
        self.cam_y = 0.0;
        self.rocks.clear();
        let mut srng = Rng::new(9001);
        let n = 96;
        for i in 0..n {
            let a = i as f32 / n as f32 * core::f32::consts::TAU;
            let r = ARENA_R + srng.range(-30.0, 40.0);
            let sc = srng.range(0.55, 1.5);
            self.rocks
                .push((a.cos() * r, a.sin() * r, sc, srng.range(0.0, 6.283)));
        }
    }

    // ─────────────────────────── утилиты ───────────────────────────

    #[inline]
    fn sfx(&mut self, kind: u32, x: f32, y: f32, gain: f32) {
        if self.sfx_left == 0 {
            return;
        }
        self.sfx_left -= 1;
        unsafe {
            js_sfx(kind, x, y, gain);
        }
    }

    #[inline]
    fn shake_add(&mut self, v: f32) {
        self.shake = (self.shake + v).min(60.0);
    }

    #[inline]
    fn next_stamp(&mut self) -> u32 {
        self.stamp_next = self.stamp_next.wrapping_add(1);
        if self.stamp_next == 0 {
            self.stamp_next = 1;
        }
        self.stamp_next
    }

    // ─────────────────────────── декали / кровь ───────────────────────────

    fn decal(&mut self, x: f32, y: f32, size: f32, r: f32, g: f32, b: f32, life: f32) {
        let i = self.decal_head;
        self.decal_head = (self.decal_head + 1) % MAX_DECALS;
        self.decals[i] = Decal {
            x,
            y,
            size,
            rot: self.rng.range(0.0, 6.283),
            life,
            max_life: life,
            r,
            g,
            b,
        };
    }

    fn part(&mut self, p: Part) {
        if self.parts.len() >= MAX_PARTS {
            // кольцевой сброс: перезаписываем самый старый
            let i = self.rng.irange(0, MAX_PARTS as u32) as usize;
            self.parts[i] = p;
        } else {
            self.parts.push(p);
        }
    }

    /// Кровь: брызги + капли-хвосты + лужа.
    fn gore(&mut self, ev: GoreEv) {
        let n = ev.amount as usize;
        for _ in 0..n {
            let a = self.rng.range(0.0, 6.283);
            let sp = self.rng.range(60.0, 420.0) * ev.power;
            let s = self.rng.range(2.4, 7.0);
            let life = self.rng.range(0.25, 0.9);
            let shade = self.rng.range(0.55, 1.15);
            let p = Part {
                x: ev.x + self.rng.sym() * 8.0,
                y: ev.y + self.rng.sym() * 8.0,
                px: ev.x,
                py: ev.y,
                vx: ev.dx * sp * 0.7 + a.cos() * sp,
                vy: ev.dy * sp * 0.7 + a.sin() * sp,
                life,
                max_life: life,
                size: s,
                rot: 0.0,
                spin: 0.0,
                r: (ev.r * shade).min(1.0),
                g: ev.g * shade * 0.35,
                b: ev.b * shade * 0.45,
                tile: T_GORE as f32,
                glow: false,
                drag: 3.6,
                h: self.rng.range(18.0, 62.0),
                vh: self.rng.range(40.0, 260.0),
            };
            self.part(p);
        }
        // лужа: несколько небольших пятен = брызги, а не пузырь
        let base = 9.0 + ev.amount * 0.42;
        let spots = 1 + (ev.amount * 0.09) as u32;
        for _ in 0..spots {
            if self.rng.f() > 0.82 {
                continue;
            }
            let ang = self.rng.range(0.0, 6.283);
            let rad = self.rng.range(0.0, base * 1.5);
            let ds = base * self.rng.range(0.45, 1.0);
            let (ox, oy) = (ang.cos() * rad, ang.sin() * rad);
            let (cr, cb) = (ev.r * 0.5, ev.b * 0.1);
            self.decal(ev.x + ox, ev.y + oy, ds, cr, 0.015, cb, 26.0);
        }
        if self.rng.f() < 0.35 {
            self.sfx(9, ev.x, ev.y, 0.35 + ev.power * 0.1);
        }
    }

    /// Кусок мяса (отлетающая вращающаяся котлета).
    fn gib(&mut self, x: f32, y: f32, power: f32, r: f32, g: f32, b: f32) {
        let a = self.rng.range(0.0, 6.283);
        let sp = self.rng.range(180.0, 700.0) * power;
        let life = self.rng.range(0.6, 1.6);
        let s = self.rng.range(7.0, 18.0);
        let p = Part {
            x,
            y,
            px: x,
            py: y,
            vx: a.cos() * sp,
            vy: a.sin() * sp,
            life,
            max_life: life,
            size: s,
            rot: self.rng.range(0.0, 6.283),
            spin: self.rng.sym() * 14.0,
            r: (r * 0.95).min(1.0),
            g: g * 0.4,
            b: b * 0.42,
            tile: T_GORE as f32,
            glow: false,
            drag: 2.4,
            h: self.rng.range(24.0, 70.0),
            vh: self.rng.range(120.0, 460.0),
        };
        self.part(p);
    }

    fn sparks(&mut self, x: f32, y: f32, n: u32, col: (f32, f32, f32), speed: f32, size: f32) {
        for _ in 0..n {
            let a = self.rng.range(0.0, 6.283);
            let sp = self.rng.range(speed * 0.3, speed);
            let life = self.rng.range(0.12, 0.4);
            let p = Part {
                x,
                y,
                px: x,
                py: y,
                vx: a.cos() * sp,
                vy: a.sin() * sp,
                life,
                max_life: life,
                size: size * self.rng.range(0.7, 1.5),
                rot: 0.0,
                spin: 0.0,
                r: col.0,
                g: col.1,
                b: col.2,
                tile: T_GLOW as f32,
                glow: true,
                drag: 6.0,
                h: 40.0,
                vh: 0.0,
            };
            self.part(p);
        }
    }

    // ─────────────────────────── сетка ───────────────────────────

    #[inline]
    fn cell_of(x: f32, y: f32) -> usize {
        let cx = (((x + ARENA_R) / CELL) as i32).clamp(0, GW as i32 - 1) as usize;
        let cy = (((y + ARENA_R) / CELL) as i32).clamp(0, GW as i32 - 1) as usize;
        cy * GW + cx
    }

    fn build_grid(&mut self) {
        let n = self.enemies.len();
        if self.gitems.len() < n {
            self.gitems.resize(n + 512, 0);
        }
        self.gcount.fill(0);
        for e in self.enemies.iter() {
            if e.dead {
                continue;
            }
            self.gcount[Self::cell_of(e.x, e.y)] += 1;
        }
        let mut acc = 0u32;
        for c in 0..GRID_TOTAL {
            self.gstart[c] = acc;
            acc += self.gcount[c];
        }
        self.gstart[GRID_TOTAL] = acc;
        self.gcur[..GRID_TOTAL].copy_from_slice(&self.gstart[..GRID_TOTAL]);
        for i in 0..n {
            let e = self.enemies[i];
            if e.dead {
                continue;
            }
            let c = Self::cell_of(e.x, e.y);
            let k = self.gcur[c] as usize;
            self.gitems[k] = i as u32;
            self.gcur[c] += 1;
        }
    }

    #[inline]
    fn for_near<F: FnMut(u32)>(gstart: &[u32], gitems: &[u32], x: f32, y: f32, r: f32, mut f: F) {
        let c0x = (((x - r + ARENA_R) / CELL) as i32).clamp(0, GW as i32 - 1);
        let c1x = (((x + r + ARENA_R) / CELL) as i32).clamp(0, GW as i32 - 1);
        let c0y = (((y - r + ARENA_R) / CELL) as i32).clamp(0, GW as i32 - 1);
        let c1y = (((y + r + ARENA_R) / CELL) as i32).clamp(0, GW as i32 - 1);
        for cy in c0y..=c1y {
            let base = (cy as usize) * GW;
            for cx in c0x..=c1x {
                let c = base + cx as usize;
                let s = gstart[c] as usize;
                let e = gstart[c + 1] as usize;
                for k in s..e {
                    f(gitems[k]);
                }
            }
        }
    }

    // ─────────────────────────── спавн ───────────────────────────

    /// Сколько тварей держим живыми на волне w.
    fn pop_target(&self, w: f32) -> usize {
        let t = 60.0 + w * 45.0 + w * w * 6.0;
        (t as usize).min(self.max_enemies)
    }

    fn next_wave(&mut self) {
        self.wave += 1;
        let w = self.wave as f32;
        // сколько мяса надо перемолоть, чтобы пойти дальше
        self.wave_target = (40.0 + w * 30.0 + w * w * 7.0) as u32;
        self.wave_spawned = 0;
        self.wave_kills = 0;
        self.wave_time = 0.0;
        self.spawn_t = 0.35;
        self.wave_gap = 0.0;
        self.boss_pending = self.wave % 5 == 0;
        self.best_wave = self.best_wave.max(self.wave);
        self.sfx(16, self.px, self.py, 0.6);
        if self.boss_pending {
            self.sfx(15, self.px, self.py, 0.9);
            for _ in 0..(1 + self.wave / 10) {
                self.spawn_one(K_BOSS);
            }
        }
    }

    fn make_enemy(&mut self, kind: u8, x: f32, y: f32) -> Enemy {
        let w = self.wave as f32;
        let hp_scale = 1.0 + (w - 1.0) * 0.13;
        let mut e = Enemy {
            x,
            y,
            vx: 0.0,
            vy: 0.0,
            hp: 10.0,
            max_hp: 10.0,
            kind,
            size: 15.0,
            speed: 140.0,
            dmg: 8.0,
            atk: 0.0,
            flash: 0.0,
            phase: self.rng.range(0.0, 6.283),
            burn: 0.0,
            stun: 0.0,
            dead: false,
            elite: false,
            stamp: 0,
            r: 0.9,
            g: 0.2,
            b: 0.25,
            spawn_t: 0.0,
        };
        match kind {
            K_RUNNER => {
                e.size = 16.0;
                e.hp = 17.0 * hp_scale;
                e.speed = (150.0 + w * 2.2).min(360.0);
                e.dmg = 9.0;
                e.r = 1.0;
                e.g = 0.5;
                e.b = 0.34;
            }
            K_SWARM => {
                e.size = 10.0;
                e.hp = 7.0 * hp_scale;
                e.speed = (205.0 + w * 2.5).min(420.0);
                e.dmg = 5.0;
                e.r = 1.0;
                e.g = 0.6;
                e.b = 0.66;
            }
            K_BRUTE => {
                e.size = 31.0;
                e.hp = 130.0 * hp_scale;
                e.speed = (78.0 + w * 0.8).min(150.0);
                e.dmg = 19.0;
                e.r = 0.82;
                e.g = 0.34;
                e.b = 0.52;
            }
            K_SPIT => {
                e.size = 19.0;
                e.hp = 36.0 * hp_scale;
                e.speed = (94.0 + w).min(190.0);
                e.dmg = 8.0;
                e.r = 0.52;
                e.g = 0.88;
                e.b = 0.5;
            }
            K_CHARGE => {
                e.size = 23.0;
                e.hp = 58.0 * hp_scale;
                e.speed = (120.0 + w * 1.4).min(300.0);
                e.dmg = 15.0;
                e.r = 1.0;
                e.g = 0.78;
                e.b = 0.34;
            }
            _ => {
                e.size = 64.0;
                e.hp = (2400.0 + w * 380.0) * (1.0 + w * 0.02);
                e.speed = 66.0 + w * 0.4;
                e.dmg = 26.0;
                e.r = 0.92;
                e.g = 0.08;
                e.b = 0.34;
            }
        }
        e.max_hp = e.hp;
        // элита
        let elite_chance = 0.05 + w * 0.004;
        if kind != K_BOSS && self.rng.f() < elite_chance {
            e.elite = true;
            e.hp *= 4.5;
            e.max_hp = e.hp;
            e.size *= 1.35;
            e.speed *= 0.86;
            e.dmg *= 1.6;
            e.r = (e.r + 0.12).min(1.0);
            e.g = (e.g + 0.12).min(1.0);
            e.b = (e.b + 0.06).min(1.0);
        }
        e
    }

    fn spawn_one(&mut self, kind: u8) {
        if self.enemies.len() >= self.max_enemies + 64 {
            return;
        }
        let a = self.rng.range(0.0, 6.283);
        let dist = self.rng.range(1250.0, 1850.0);
        let mut x = self.px + a.cos() * dist;
        let mut y = self.py + a.sin() * dist;
        // внутрь арены
        let d = (x * x + y * y).sqrt();
        let lim = ARENA_R - 90.0;
        if d > lim {
            x = x / d * lim;
            y = y / d * lim;
        }
        let e = self.make_enemy(kind, x, y);
        if self.rng.f() < 0.7 {
            self.sparks(x, y, 4, (1.0, 0.25, 0.35), 160.0, 14.0);
        }
        self.enemies.push(e);
    }

    fn pick_kind(&mut self) -> u8 {
        let w = self.wave;
        let r = self.rng.f();
        // ранние волны — мясо, позже — злее
        let brute = (0.05 + w as f32 * 0.005).min(0.11);
        let spit = (0.05 + w as f32 * 0.006).min(0.12);
        let charge = (0.05 + w as f32 * 0.007).min(0.14);
        let swarm = (0.22 + w as f32 * 0.006).min(0.36);
        if r < brute {
            K_BRUTE
        } else if r < brute + spit {
            K_SPIT
        } else if r < brute + spit + charge {
            K_CHARGE
        } else if r < brute + spit + charge + swarm {
            K_SWARM
        } else {
            K_RUNNER
        }
    }

    fn spawn_logic(&mut self, dt: f32) {
        if self.wave_gap > 0.0 {
            self.wave_gap -= dt;
            if self.wave_gap <= 0.0 {
                self.next_wave();
            }
            return;
        }
        self.wave_time += dt;
        let alive = self.enemies.iter().filter(|e| !e.dead).count();
        let want = self.pop_target(self.wave as f32);
        let spawned_total = self.wave_spawned;
        let kill_target = self.wave_target;

        // держим население около цели волны
        if alive < want && spawned_total < kill_target + want as u32 {
            self.spawn_t -= dt;
            let mut guard = 0;
            while self.spawn_t <= 0.0 && guard < 10 {
                guard += 1;
                let deficit = want.saturating_sub(alive) as f32;
                let burst = (deficit * 0.35).ceil().clamp(1.0, 90.0) as u32;
                for _ in 0..burst {
                    if self.enemies.len() >= self.max_enemies {
                        break;
                    }
                    let k = self.pick_kind();
                    self.spawn_one(k);
                    self.wave_spawned += 1;
                }
                self.spawn_t += 0.055;
            }
            if self.spawn_t > 0.2 {
                self.spawn_t = 0.2;
            }
        }

        // волна закончена: перемололи нужное количество или вышло время
        if self.wave_kills >= kill_target || (self.wave_time > 26.0 && alive < want) {
            self.wave_gap = 1.6;
            self.sfx(16, self.px, self.py, 0.45);
        }
    }

    // ─────────────────────────── игрок ───────────────────────────

    fn update_player(&mut self, dt: f32, input: u32, mx: f32, my: f32) {
        if self.gameover {
            self.hp = 0.0;
            return;
        }
        let rage_on = self.rage_t > 0.0;

        // прицел: точка на земле под курсором; если курсор почти в ногах —
        // берём горизонтальное направление луча (устойчиво у центра экрана)
        let (wx, wz) = self.cam.ground_hit(mx, my);
        let dxa = wx - self.px;
        let dza = wz - self.py;
        if dxa * dxa + dza * dza > 900.0 {
            self.aim = dza.atan2(dxa);
        } else if let Some((hx, hz)) = self.cam.ray_xz(mx, my) {
            self.aim = hz.atan2(hx);
        }

        // движение
        let mut dx: f32 = 0.0;
        let mut dy: f32 = 0.0;
        if input & 1 != 0 {
            dy -= 1.0;
        }
        if input & 2 != 0 {
            dy += 1.0;
        }
        if input & 4 != 0 {
            dx -= 1.0;
        }
        if input & 8 != 0 {
            dx += 1.0;
        }
        let l = (dx * dx + dy * dy).sqrt();
        if l > 0.0 {
            dx /= l;
            dy /= l;
        }

        // рывок
        if input & 64 != 0 && self.dash_cd <= 0.0 && (l > 0.0) {
            self.dash_cd = 1.8;
            self.dash_t = 0.16;
            self.dash_dx = dx;
            self.dash_dy = dy;
            self.sfx(14, self.px, self.py, 0.5);
            // кровавый след
            for _ in 0..14 {
                let p = Part {
                    x: self.px,
                    y: self.py,
                    px: self.px,
                    py: self.py,
                    vx: self.rng.sym() * 150.0,
                    vy: self.rng.sym() * 150.0,
                    life: 0.4,
                    max_life: 0.4,
                    size: self.rng.range(4.0, 10.0),
                    rot: 0.0,
                    spin: 0.0,
                    r: 0.85,
                    g: 0.1,
                    b: 0.14,
                    tile: T_GORE as f32,
                    glow: false,
                    drag: 5.0,
                    h: 20.0,
                    vh: 60.0,
                };
                self.part(p);
            }
        }
        self.dash_cd = (self.dash_cd - dt).max(0.0);

        let mut sp = 545.0 * if rage_on { 1.22 } else { 1.0 };
        if self.dash_t > 0.0 {
            self.dash_t -= dt;
            sp = 2350.0;
            dx = self.dash_dx;
            dy = self.dash_dy;
            // взрыв крови за спиной
            if self.rng.f() < 0.6 {
                self.sparks(self.px, self.py, 2, (1.0, 0.15, 0.2), 200.0, 9.0);
            }
        }

        self.pvx += (dx * sp - self.pvx) * (dt * 14.0).min(1.0);
        self.pvy += (dy * sp - self.pvy) * (dt * 14.0).min(1.0);
        self.px += self.pvx * dt;
        self.py += self.pvy * dt;

        // границы арены
        let d = (self.px * self.px + self.py * self.py).sqrt();
        let lim = ARENA_R - self.player_r - 6.0;
        if d > lim {
            self.px = self.px / d * lim;
            self.py = self.py / d * lim;
        }

        // ярость
        self.rage_t = (self.rage_t - dt).max(0.0);
        if input & 128 != 0 && self.rage >= 1.0 && self.rage_t <= 0.0 {
            self.rage = 0.0;
            self.rage_t = 6.5;
            self.shake_add(26.0);
            self.sfx(13, self.px, self.py, 1.0);
            self.sparks(self.px, self.py, 60, (1.0, 0.3, 0.15), 900.0, 22.0);
            self.boom_pending = true;
            self.gore(GoreEv {
                x: self.px,
                y: self.py,
                dx: 0.0,
                dy: 0.0,
                amount: 40.0,
                power: 1.4,
                r: 0.9,
                g: 0.1,
                b: 0.1,
            });
        }
        if rage_on {
            self.rage_t -= 0.0;
            if self.rng.f() < 0.55 {
                let ox = self.px + self.rng.sym() * 26.0;
                let oy = self.py + self.rng.sym() * 26.0;
                self.sparks(ox, oy, 1, (1.0, 0.45, 0.1), 120.0, 12.0);
            }
        }

        // стрельба
        self.fire_cd -= dt;
        self.muzzle = (self.muzzle - dt * 6.0).max(0.0);
        let firing = input & 16 != 0;
        let melee_btn = input & 32 != 0;
        if melee_btn {
            // ПКМ — всегда бензопила, независимо от выбранного ствола
            self.saw_tick(dt);
        } else if firing && self.fire_cd <= 0.0 {
            self.fire();
        }

        self.hurt_flash = (self.hurt_flash - dt * 2.4).max(0.0);
        self.iframes = (self.iframes - dt).max(0.0);
        self.heal_pool = (self.heal_pool + dt * 5.0).min(5.0);
        // регенерация ярости от комбо
        self.combot = (self.combot - dt).max(0.0);
        if self.combot <= 0.0 && self.combo > 0 {
            self.combo = 0;
        }
    }

    fn fire(&mut self) {
        let rage_on = self.rage_t > 0.0;
        let rate_mul = if rage_on { 1.9 } else { 1.0 };
        let dmg_mul = if rage_on { 1.75 } else { 1.0 };
        let idx = self.weapon.min(WEAPON_COUNT - 1);
        let w = &WEAPONS[idx];
        let kind = w.kind;
        let rate = w.rate * rate_mul;
        let dmg = w.dmg * dmg_mul;
        let speed = w.speed;
        let spread = w.spread;
        let pellets = w.pellets;
        let life = w.life;
        let pierce = w.pierce;
        let splash = w.splash;
        let sradius = w.sradius;
        let shake = w.shake;
        let knock = w.knock;

        self.fire_cd = 1.0 / rate.max(0.05);
        let ang0 = self.aim;
        let ox = self.px + ang0.cos() * (self.player_r + 14.0);
        let oy = self.py + ang0.sin() * (self.player_r + 14.0);
        self.muzzle = 1.0;
        self.shake_add(shake);
        self.pvx -= ang0.cos() * knock * 0.55;
        self.pvy -= ang0.sin() * knock * 0.55;

        match kind {
            W_SAW => {
                self.saw_tick(0.05);
            }
            W_FLAME => {
                let a = ang0 + self.rng.sym() * spread;
                self.spawn_bullet(
                    B_FLAME, ox, oy, a, speed, dmg, 11.0, life, pierce, splash, sradius, false,
                );
                if self.rng.f() < 0.6 {
                    self.sfx(4, self.px, self.py, 0.18);
                }
                self.sparks(ox, oy, 1, (1.0, 0.6, 0.15), 200.0, 12.0);
            }
            W_RAIL => {
                self.spawn_bullet(
                    B_RAIL, ox, oy, ang0, speed, dmg, 7.0, life, pierce, splash, sradius, false,
                );
                self.sfx(5, self.px, self.py, 0.9);
                self.sparks(ox, oy, 26, (0.55, 0.9, 1.0), 700.0, 14.0);
            }
            W_BFG => {
                self.spawn_bullet(
                    B_BFG, ox, oy, ang0, speed, dmg, 30.0, life, pierce, splash, sradius, false,
                );
                self.sfx(7, self.px, self.py, 1.0);
                self.shake_add(16.0);
            }
            W_ROCKET => {
                let a = ang0 + self.rng.sym() * spread;
                self.spawn_bullet(
                    B_ROCKET, ox, oy, a, speed, dmg, 12.0, life, pierce, splash, sradius, false,
                );
                self.sfx(3, self.px, self.py, 0.8);
            }
            _ => {
                // пули/дробь/миниган
                for i in 0..pellets {
                    let a = ang0 + self.rng.sym() * spread * (if i == 0 { 0.6 } else { 1.0 });
                    let bkind = if kind == W_SHOTGUN { B_SHOT } else { B_SMALL };
                    let spd = speed * self.rng.range(0.92, 1.08);
                    let sz = match kind {
                        W_SHOTGUN => 5.0,
                        W_MINIGUN => 6.0,
                        _ => 6.5,
                    };
                    self.spawn_bullet(
                        bkind, ox, oy, a, spd, dmg, sz, life, pierce, splash, sradius, false,
                    );
                    self.sparks(ox, oy, 1, (1.0, 0.85, 0.4), 420.0, 9.0);
                }
                let (sk, gain) = match kind {
                    W_SHOTGUN => (1, 0.85),
                    W_MINIGUN => (2, 0.28),
                    _ => (0, 0.42),
                };
                self.sfx(sk, self.px, self.py, gain);
            }
        }
    }

    fn saw_tick(&mut self, dt: f32) {
        // бензопила: конус перед игроком
        let range = 118.0;
        let half_arc = 0.85;
        let mut hits = 0;
        let mut dmg_total = 0.0;
        let aim = self.aim;
        let rage_on = self.rage_t > 0.0;
        let dmg = 26.0 * if rage_on { 1.8 } else { 1.0 } * (dt * 22.0).max(0.35);
        let px = self.px;
        let py = self.py;
        self.scratch.clear();
        {
            let (gs, gi) = (&self.gstart, &self.gitems);
            Self::for_near(
                gs,
                gi,
                px + aim.cos() * 60.0,
                py + aim.sin() * 60.0,
                range,
                |i| {
                    self.scratch.push(i);
                },
            );
        }
        let list = std::mem::take(&mut self.scratch);
        let n_live = self.enemies.len();
        for &i in list.iter() {
            if i as usize >= n_live {
                continue;
            }
            let e = &mut self.enemies[i as usize];
            if e.dead {
                continue;
            }
            let dx = e.x - px;
            let dy = e.y - py;
            let d = (dx * dx + dy * dy).sqrt();
            if d > range + e.size {
                continue;
            }
            let a = dy.atan2(dx);
            let mut da = a - aim;
            while da > 3.14159 {
                da -= 6.28318;
            }
            while da < -3.14159 {
                da += 6.28318;
            }
            if da.abs() > half_arc {
                continue;
            }
            hits += 1;
            dmg_total += dmg;
            e.hp -= dmg;
            e.flash = 1.0;
            e.vx += dx / d * 420.0;
            e.vy += dy / d * 420.0;
            e.stun = 0.12;
            let ex = e.x;
            let ey = e.y;
            let (er, eg, eb) = (e.r, e.g, e.b);
            let ev = GoreEv {
                x: ex,
                y: ey,
                dx: dx / d,
                dy: dy / d,
                amount: 7.0,
                power: 1.5,
                r: er,
                g: eg,
                b: eb,
            };
            self.gore_ev.push(ev);
            if e.hp <= 0.0 {
                e.dead = true;
                self.kills += 1;
            }
        }
        self.scratch = list;
        if hits > 0 {
            self.shake_add(2.0 + hits as f32 * 0.4);
            self.sfx(6, px, py, 0.22);
            let _ = dmg_total;
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn spawn_bullet(
        &mut self,
        kind: u8,
        x: f32,
        y: f32,
        ang: f32,
        speed: f32,
        dmg: f32,
        size: f32,
        life: f32,
        pierce: u16,
        splash: f32,
        sradius: f32,
        hostile: bool,
    ) {
        if self.bullets.len() >= MAX_BULLETS {
            return;
        }
        let stamp = self.next_stamp();
        self.bullets.push(Bullet {
            x,
            y,
            vx: ang.cos() * speed,
            vy: ang.sin() * speed,
            life,
            dmg,
            size,
            kind,
            pierce,
            hostile,
            splash,
            sradius,
            stamp,
            travel: 0.0,
        });
    }

    fn hurt_player(&mut self, dmg: f32, from_x: f32, from_y: f32) {
        if self.gameover || self.rage_t > 0.0 || self.dash_t > 0.0 || self.iframes > 0.0 {
            return;
        }
        self.iframes = 0.3;
        self.hp -= dmg;
        self.hurt_flash = 1.0;
        self.shake_add(6.0 + dmg * 0.5);
        self.combo = 0;
        self.combot = 0.0;
        self.sfx(17, self.px, self.py, 0.7);
        let dx = self.px - from_x;
        let dy = self.py - from_y;
        let d = (dx * dx + dy * dy).sqrt().max(0.001);
        self.pvx += dx / d * 180.0;
        self.pvy += dy / d * 180.0;
        self.gore(GoreEv {
            x: self.px,
            y: self.py,
            dx: dx / d,
            dy: dy / d,
            amount: 10.0,
            power: 1.0,
            r: 0.95,
            g: 0.12,
            b: 0.16,
        });
        if self.hp <= 0.0 {
            self.hp = 0.0;
            self.gameover = true;
            self.shake_add(40.0);
            self.sfx(18, self.px, self.py, 1.0);
            for _ in 0..10 {
                self.gib(self.px, self.py, 1.6, 0.9, 0.15, 0.2);
            }
        }
    }

    // ─────────────────────────── враги ───────────────────────────

    fn update_enemies(&mut self, dt: f32) {
        let n = self.enemies.len();
        self.steer.clear();
        self.steer.resize(n, (0.0, 0.0));
        let px = self.px;
        let py = self.py;

        // проход 1: руление + расталкивание
        for i in 0..n {
            let e = &self.enemies[i];
            if e.dead {
                continue;
            }
            let dx = px - e.x;
            let dy = py - e.y;
            let d = (dx * dx + dy * dy).sqrt().max(0.001);
            let mut ax = dx / d;
            let mut ay = dy / d;
            // блуждание, чтобы толпа не была монолитной
            let wob = (self.time * 2.0 + e.phase).sin() * 0.22;
            let ca = wob.cos();
            let sa = wob.sin();
            let (nx, ny) = (ax * ca - ay * sa, ax * sa + ay * ca);
            ax = nx;
            ay = ny;
            // расталкивание соседей
            let mut sx = 0.0;
            let mut sy = 0.0;
            let mut checks = 0;
            {
                let gs = &self.gstart;
                let gi = &self.gitems;
                let en = &self.enemies;
                let ex = e.x;
                let ey = e.y;
                let esz = e.size;
                Self::for_near(gs, gi, ex, ey, esz * 2.0, |j| {
                    let j = j as usize;
                    if j == i || checks >= 7 {
                        return;
                    }
                    let o = &en[j];
                    if o.dead {
                        return;
                    }
                    let ox = ex - o.x;
                    let oy = ey - o.y;
                    let rr = esz + o.size;
                    let d2 = ox * ox + oy * oy;
                    if d2 > 0.001 && d2 < rr * rr {
                        let dd = d2.sqrt();
                        let push = (1.0 - dd / rr) * 3.1;
                        sx += ox / dd * push;
                        sy += oy / dd * push;
                        checks += 1;
                    }
                });
            }
            // преследование боссом/плевком — свои манеры
            if e.kind == K_SPIT && d < 520.0 {
                // держит дистанцию
                ax *= -0.55;
                ay *= -0.55;
            }
            let mut fx = ax + sx;
            let mut fy = ay + sy;
            let fl = (fx * fx + fy * fy).sqrt();
            if fl > 1.35 {
                fx = fx / fl * 1.35;
                fy = fy / fl * 1.35;
            }
            self.steer[i] = (fx, fy);
        }

        // проход 2: применение
        for i in 0..n {
            let e = &mut self.enemies[i];
            if e.dead {
                continue;
            }
            let (ax, ay) = self.steer[i];
            let burn_mul = if e.burn > 0.0 { 1.12 } else { 1.0 };
            let spd = if e.stun > 0.0 {
                e.speed * 0.18
            } else {
                e.speed * burn_mul
            };
            e.vx *= 0.86f32.powf(dt * 8.0);
            e.vy *= 0.86f32.powf(dt * 8.0);
            e.x += (ax * spd + e.vx) * dt;
            e.y += (ay * spd + e.vy) * dt;
            let lim = ARENA_R - e.size;
            let d = (e.x * e.x + e.y * e.y).sqrt();
            if d > lim {
                e.x = e.x / d * lim;
                e.y = e.y / d * lim;
            }
            e.flash = (e.flash - dt * 4.0).max(0.0);
            e.phase += dt * 4.0;
            e.atk = (e.atk - dt).max(0.0);
            e.stun = (e.stun - dt).max(0.0);
            if e.spawn_t > 0.0 {
                e.spawn_t = (e.spawn_t - dt).max(0.0);
            }
            if e.burn > 0.0 {
                e.burn = (e.burn - dt).max(0.0);
                e.hp -= 16.0 * dt;
                if e.hp <= 0.0 {
                    e.dead = true;
                    self.kills += 1;
                }
            }
        }

        // проход 3: атаки (нужен &mut self для урона и снарядов)
        let px2 = self.px;
        let py2 = self.py;
        let pr = self.player_r;
        let mut dmg_to_player = 0.0f32;
        let mut dmg_from = (0.0f32, 0.0f32);
        let time = self.time;
        for i in 0..n {
            let e = self.enemies[i];
            if e.dead {
                continue;
            }
            let dx = px2 - e.x;
            let dy = py2 - e.y;
            let d = (dx * dx + dy * dy).sqrt();
            if d > 1300.0 {
                continue;
            }
            match e.kind {
                K_SPIT => {
                    if e.atk <= 0.0 && d < 980.0 && d > 120.0 {
                        self.enemies[i].atk = 2.1;
                        let a = dy.atan2(dx) + self.rng.sym() * 0.06;
                        self.spawn_bullet(
                            B_SPIT,
                            e.x + dx / d * e.size,
                            e.y + dy / d * e.size,
                            a,
                            470.0,
                            e.dmg,
                            9.0,
                            3.2,
                            0,
                            0.0,
                            0.0,
                            true,
                        );
                        self.sfx(11, e.x, e.y, 0.3);
                    }
                }
                K_BOSS => {
                    if e.atk <= 0.0 {
                        self.enemies[i].atk = 3.0;
                        // веер
                        let base = self.rng.range(0.0, 6.283);
                        for k in 0..8 {
                            let a = base + k as f32 * 0.785;
                            self.spawn_bullet(
                                B_BOSSBALL,
                                e.x,
                                e.y,
                                a,
                                330.0,
                                e.dmg * 0.75,
                                16.0,
                                4.5,
                                0,
                                0.0,
                                0.0,
                                true,
                            );
                        }
                        self.sfx(15, e.x, e.y, 0.55);
                    }
                    if (time + e.phase) % 5.0 < 0.02 {
                        // призывает свиту
                        for _ in 0..3 {
                            self.spawn_one(K_SWARM);
                        }
                    }
                }
                _ => {}
            }
            if d < e.size + pr && e.atk <= 0.0 {
                dmg_to_player += e.dmg;
                dmg_from = (e.x, e.y);
                self.enemies[i].atk = 0.75;
                // врага отбрасывает от игрока
                let nx = -dx / d.max(0.001);
                let ny = -dy / d.max(0.001);
                self.enemies[i].vx += nx * 150.0;
                self.enemies[i].vy += ny * 150.0;
            }
        }
        if dmg_to_player > 0.0 {
            self.hurt_player(dmg_to_player.min(14.0), dmg_from.0, dmg_from.1);
        }
    }

    // ─────────────────────────── пули ───────────────────────────

    fn update_bullets(&mut self, dt: f32) {
        let mut i = 0;
        while i < self.bullets.len() {
            let mut b = self.bullets[i];
            b.life -= dt;
            let mut remove = false;

            if b.life <= 0.0 {
                remove = true;
                self.bullet_end(&b, b.x, b.y);
            }

            if !remove {
                let speed = (b.vx * b.vx + b.vy * b.vy).sqrt();
                let steps = ((speed * dt / 26.0).ceil() as i32).clamp(1, 12);
                let sdt = dt / steps as f32;
                let mut hit_buf = [0u32; 48];
                for _ in 0..steps {
                    if remove {
                        break;
                    }
                    let nx = b.x + b.vx * sdt;
                    let ny = b.y + b.vy * sdt;
                    b.travel += speed * sdt;
                    b.x = nx;
                    b.y = ny;

                    // вылет за арену
                    let dd = (b.x * b.x + b.y * b.y).sqrt();
                    if dd > ARENA_R {
                        remove = true;
                        self.bullet_end(&b, b.x, b.y);
                        break;
                    }

                    if b.hostile {
                        let dx = self.px - b.x;
                        let dy = self.py - b.y;
                        if dx * dx + dy * dy < (self.player_r + b.size) * (self.player_r + b.size) {
                            let dmg = b.dmg;
                            let bx = b.x;
                            let by = b.y;
                            self.hurt_player(dmg, bx, by);
                            self.sparks(bx, by, 6, (0.4, 1.0, 0.5), 320.0, 10.0);
                            remove = true;
                            break;
                        }
                    } else {
                        let mut hit_n = 0usize;
                        {
                            let gs = &self.gstart;
                            let gi = &self.gitems;
                            let en = &self.enemies;
                            let bx = b.x;
                            let by = b.y;
                            let bs = b.size;
                            Self::for_near(gs, gi, bx, by, bs + 92.0, |j| {
                                if hit_n >= 47 {
                                    return;
                                }
                                let o = &en[j as usize];
                                if o.dead {
                                    return;
                                }
                                let ox = o.x - bx;
                                let oy = o.y - by;
                                let rr = o.size + bs;
                                if ox * ox + oy * oy <= rr * rr {
                                    hit_buf[hit_n] = j;
                                    hit_n += 1;
                                }
                            });
                        }
                        if hit_n > 0 {
                            for k in 0..hit_n {
                                let idx = hit_buf[k] as usize;
                                if idx >= self.enemies.len() {
                                    continue;
                                }
                                let mut e = self.enemies[idx];
                                if e.dead || e.stamp == b.stamp {
                                    continue;
                                }
                                e.stamp = b.stamp;
                                e.hp -= b.dmg;
                                e.flash = 1.0;
                                let d = ((e.x - b.x) * (e.x - b.x) + (e.y - b.y) * (e.y - b.y))
                                    .sqrt()
                                    .max(0.001);
                                let kx = b.vx / speed.max(0.001);
                                let ky = b.vy / speed.max(0.001);
                                e.vx += kx * 60.0;
                                e.vy += ky * 60.0;
                                e.stun = 0.08;
                                let died = e.hp <= 0.0;
                                if died {
                                    e.dead = true;
                                }
                                self.enemies[idx] = e;
                                let ev = GoreEv {
                                    x: e.x,
                                    y: e.y,
                                    dx: kx,
                                    dy: ky,
                                    amount: if b.kind == B_SHOT { 4.0 } else { 6.0 },
                                    power: 0.9 + b.dmg * 0.004,
                                    r: e.r,
                                    g: e.g,
                                    b: e.b,
                                };
                                self.gore_ev.push(ev);
                                if b.kind == B_FLAME {
                                    self.enemies[idx].burn = 2.2;
                                    self.sparks(e.x, e.y, 2, (1.0, 0.55, 0.12), 220.0, 13.0);
                                } else {
                                    self.sparks(e.x, e.y, 3, (1.0, 0.75, 0.35), 380.0, 8.0);
                                }
                                if died {
                                    self.on_kill(idx);
                                }
                                let _ = d;
                                if b.pierce == 0 {
                                    remove = true;
                                    break;
                                } else {
                                    b.pierce -= 1;
                                }
                            }
                        }
                    }
                }
                // след
                match b.kind {
                    B_ROCKET => {
                        if self.rng.f() < 0.9 {
                            self.sparks(
                                b.x - b.vx * 0.01,
                                b.y - b.vy * 0.01,
                                1,
                                (1.0, 0.6, 0.2),
                                90.0,
                                12.0,
                            );
                        }
                    }
                    B_BFG => {
                        if self.rng.f() < 0.9 {
                            self.sparks(b.x, b.y, 2, (0.6, 1.0, 0.35), 260.0, 18.0);
                        }
                    }
                    B_FLAME => {
                        self.sparks(b.x, b.y, 1, (1.0, 0.45, 0.1), 120.0, 15.0);
                    }
                    _ => {}
                }
            }

            if remove {
                self.bullets.swap_remove(i);
            } else {
                self.bullets[i] = b;
                i += 1;
            }
        }
    }

    fn bullet_end(&mut self, b: &Bullet, x: f32, y: f32) {
        match b.kind {
            B_ROCKET => self.explode(x, y, b.sradius, b.dmg + b.splash, (1.0, 0.55, 0.2), 1.0),
            B_BFG => self.explode(x, y, b.sradius, b.dmg, (0.55, 1.0, 0.3), 1.9),
            B_SPIT | B_BOSSBALL => {
                self.sparks(x, y, 5, (0.4, 1.0, 0.5), 200.0, 10.0);
            }
            _ => {}
        }
    }

    fn explode(&mut self, x: f32, y: f32, radius: f32, dmg: f32, col: (f32, f32, f32), power: f32) {
        self.shake_add(10.0 * power);
        self.sfx(10, x, y, 0.85);
        // визуал
        for _ in 0..((24.0 * power) as u32) {
            let a = self.rng.range(0.0, 6.283);
            let sp = self.rng.range(120.0, 900.0) * power;
            let life = self.rng.range(0.25, 0.75);
            let p = Part {
                x,
                y,
                px: x,
                py: y,
                vx: a.cos() * sp,
                vy: a.sin() * sp,
                life,
                max_life: life,
                size: self.rng.range(10.0, 34.0) * power,
                rot: 0.0,
                spin: 0.0,
                r: col.0,
                g: col.1,
                b: col.2,
                tile: T_GLOW as f32,
                glow: true,
                drag: 3.0,
                h: 45.0,
                vh: 0.0,
            };
            self.part(p);
        }
        for _ in 0..5 {
            let s2 = radius * self.rng.range(0.10, 0.26);
            let ox = self.rng.sym() * radius * 0.6;
            let oy = self.rng.sym() * radius * 0.6;
            self.decal(x + ox, y + oy, s2, 0.2, 0.02, 0.04, 26.0);
        }
        // урон по области
        self.scratch.clear();
        {
            let (gs, gi) = (&self.gstart, &self.gitems);
            Self::for_near(gs, gi, x, y, radius, |i| {
                self.scratch.push(i);
            });
        }
        let list = std::mem::take(&mut self.scratch);
        let n_live = self.enemies.len();
        for &i in list.iter() {
            let idx = i as usize;
            if idx >= n_live {
                continue;
            }
            let mut e = self.enemies[idx];
            if e.dead {
                continue;
            }
            let dx = e.x - x;
            let dy = e.y - y;
            let d = (dx * dx + dy * dy).sqrt();
            if d > radius + e.size {
                continue;
            }
            let falloff = 1.0 - (d / (radius + e.size)).clamp(0.0, 1.0) * 0.65;
            e.hp -= dmg * falloff;
            e.flash = 1.0;
            let dd = d.max(0.001);
            e.vx += dx / dd * 900.0 * power;
            e.vy += dy / dd * 900.0 * power;
            e.stun = 0.35;
            let died = e.hp <= 0.0;
            if died {
                e.dead = true;
            }
            self.enemies[idx] = e;
            let ev = GoreEv {
                x: e.x,
                y: e.y,
                dx: dx / dd,
                dy: dy / dd,
                amount: 12.0 * power,
                power: 2.0 * power,
                r: e.r,
                g: e.g,
                b: e.b,
            };
            self.gore_ev.push(ev);
            if died {
                self.on_kill(idx);
            }
        }
        self.scratch = list;
    }

    fn on_kill(&mut self, idx: usize) {
        let e = self.enemies[idx];
        self.kills += 1;
        self.wave_kills += 1;
        self.combo += 1;
        self.combot = 2.6;
        let mult = 1.0 + (self.combo as f32 * 0.05).min(9.0);
        let base = match e.kind {
            K_BOSS => 4000.0,
            K_BRUTE => 120.0,
            _ => 40.0,
        };
        self.score += base * mult * if e.elite { 2.5 } else { 1.0 };
        self.rage = (self.rage + if e.kind == K_BOSS { 0.35 } else { 0.012 }).min(1.0);
        let heal = 0.35f32.min(self.heal_pool);
        self.heal_pool -= heal;
        self.hp = (self.hp + heal).min(self.max_hp);

        // гора мяса
        let goro = if e.kind == K_BOSS {
            90.0
        } else if e.elite {
            45.0
        } else {
            26.0
        };
        let ev = GoreEv {
            x: e.x,
            y: e.y,
            dx: 0.0,
            dy: 0.0,
            amount: goro,
            power: if e.kind == K_BOSS { 2.4 } else { 1.3 },
            r: e.r,
            g: e.g,
            b: e.b,
        };
        self.gore(ev);
        let gibs = if e.kind == K_BOSS {
            26
        } else if e.elite {
            8
        } else {
            4
        };
        for _ in 0..gibs {
            self.gib(
                e.x,
                e.y,
                if e.kind == K_BOSS { 2.2 } else { 1.2 },
                e.r,
                e.g,
                e.b,
            );
        }
        for _ in 0..3 {
            let dsize = e.size * self.rng.range(0.7, 1.5);
            let ox = self.rng.sym() * e.size * 0.9;
            let oy = self.rng.sym() * e.size * 0.9;
            let cr = e.r * 0.5;
            let cb = e.b * 0.1;
            self.decal(e.x + ox, e.y + oy, dsize, cr, 0.015, cb, 34.0);
        }
        if self.kills % 12 == 0 && self.pickups.len() < MAX_PICKUPS {
            let kind = if self.hp < self.max_hp * 0.75 { 0 } else { 1 };
            self.pickups.push(Pickup {
                x: e.x,
                y: e.y,
                kind,
                life: 22.0,
                phase: self.rng.range(0.0, 6.283),
            });
        }
        if e.kind == K_BOSS {
            self.shake_add(34.0);
            self.sfx(18, e.x, e.y, 1.0);
            self.pickups.push(Pickup {
                x: e.x,
                y: e.y,
                kind: 0,
                life: 26.0,
                phase: 0.0,
            });
        }
        self.sfx(12, e.x, e.y, 0.5);
    }

    // ─────────────────────────── частицы/пикапы ───────────────────────────

    fn update_particles(&mut self, dt: f32) {
        let mut i = 0;
        while i < self.parts.len() {
            let p = &mut self.parts[i];
            p.px = p.x;
            p.py = p.y;
            let drag = 1.0 - (p.drag * dt).min(0.9);
            p.vx *= drag;
            p.vy *= drag;
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.rot += p.spin * dt;
            // вертикаль: мясо летит по дуге и падает на землю
            p.vh -= 1500.0 * dt;
            p.h += p.vh * dt;
            if p.h < 0.0 {
                p.h = 0.0;
                p.vh = -p.vh * 0.22;
                if p.vh.abs() < 40.0 {
                    p.vh = 0.0;
                }
            }
            p.life -= dt;
            if p.life <= 0.0 {
                self.parts.swap_remove(i);
            } else {
                i += 1;
            }
        }
        if self.parts.len() > self.max_parts_seen {
            self.max_parts_seen = self.parts.len();
        }

        for d in self.decals.iter_mut() {
            if d.life > 0.0 {
                d.life -= dt;
            }
        }

        // пикапы
        let px = self.px;
        let py = self.py;
        let pr = self.player_r;
        let mut i = 0;
        while i < self.pickups.len() {
            let mut p = self.pickups[i];
            p.life -= dt;
            p.phase += dt * 3.0;
            let dx = px - p.x;
            let dy = py - p.y;
            let d2 = dx * dx + dy * dy;
            // магнит
            if d2 < 420.0 * 420.0 {
                let d = d2.sqrt().max(1.0);
                p.x += dx / d * 320.0 * dt;
                p.y += dy / d * 320.0 * dt;
            }
            if d2 < (pr + 30.0) * (pr + 30.0) {
                match p.kind {
                    0 => {
                        self.hp = (self.hp + 32.0).min(self.max_hp);
                        self.sfx(12, p.x, p.y, 0.8);
                        self.sparks(p.x, p.y, 14, (1.0, 0.35, 0.45), 320.0, 14.0);
                    }
                    _ => {
                        self.rage = (self.rage + 0.45).min(1.0);
                        self.sfx(12, p.x, p.y, 0.8);
                        self.sparks(p.x, p.y, 14, (1.0, 0.7, 0.2), 320.0, 14.0);
                    }
                }
                self.pickups.swap_remove(i);
                continue;
            }
            if p.life <= 0.0 {
                self.pickups.swap_remove(i);
                continue;
            }
            self.pickups[i] = p;
            i += 1;
        }
    }

    // ─────────────────────────── камера ───────────────────────────

    fn update_camera(&mut self, dt: f32) {
        let k = (dt * 7.0).min(1.0);
        self.cam_x += (self.px - self.cam_x) * k;
        self.cam_y += (self.py - self.cam_y) * k;
        // чем больше орда — тем дальше камера (лучше видно месиво)
        let alive = self.enemies.len() as f32;
        let crowd = (alive / 1500.0).clamp(0.0, 1.0);
        let scale = (self.vh / 760.0).clamp(0.72, 1.7);
        let want_h = scale * 800.0 * (1.0 + crowd * 0.35);
        let want_d = want_h * 1.08;
        let s = (dt * 2.2).min(1.0);
        self.cam_h += (want_h - self.cam_h) * s;
        self.cam_d += (want_d - self.cam_d) * s;
        self.shake *= 0.88f32.powf(dt * 60.0);
        let sh = self.shake;
        let yaw: f32 = 0.14;
        let (sy, cy) = yaw.sin_cos();
        let sx = (self.time * 91.0).sin() * sh * 2.0;
        let sz = (self.time * 71.0).cos() * sh * 2.0;
        self.cam.eye = [
            self.cam_x + self.cam_d * sy + sx,
            self.cam_h,
            self.cam_y + self.cam_d * cy + sz,
        ];
        self.cam.target = [self.cam_x, 30.0, self.cam_y];
        self.cam.vw = self.vw;
        self.cam.vh = self.vh;
        self.cam.update();
        self.vp_arr = self.cam.vp;
        self.cam_arr[0] = self.cam.eye[0];
        self.cam_arr[1] = self.cam.eye[1];
        self.cam_arr[2] = self.cam.eye[2];
        self.cam_arr[3] = self.cam.fov_y;
        self.cam_arr[4] = self.cam_h * 0.95;
        self.cam_arr[5] = self.cam_h * 3.6;
        self.cam_arr[6] = self.hurt_flash;
        self.cam_arr[7] = if self.gameover { 1.0 } else { 0.0 };
        // базис камеры для билбордов и земли — считаем один раз здесь
        let f = norm3([
            self.cam.target[0] - self.cam.eye[0],
            self.cam.target[1] - self.cam.eye[1],
            self.cam.target[2] - self.cam.eye[2],
        ]);
        let r = norm3([-f[2], 0.0, f[0]]);
        let u = [
            r[1] * f[2] - r[2] * f[1],
            r[2] * f[0] - r[0] * f[2],
            r[0] * f[1] - r[1] * f[0],
        ];
        self.cam_arr[8] = f[0];
        self.cam_arr[9] = f[1];
        self.cam_arr[10] = f[2];
        self.cam_arr[11] = r[0];
        self.cam_arr[12] = r[1];
        self.cam_arr[13] = r[2];
        self.cam_arr[14] = u[0];
        self.cam_arr[15] = u[1];
        self.cam_arr[16] = u[2];
        self.cam_arr[17] = self.cam.target[0];
        self.cam_arr[18] = self.cam.target[1];
        self.cam_arr[19] = self.cam.target[2];
        self.cam_arr[20] = ARENA_R;
        self.cam_arr[21] = self.time;
        self.cam_arr[22] = self.cam.fov_y;
    }

    // ─────────────────────────── шаг ───────────────────────────

    pub fn step(&mut self, dt_in: f32, input: u32, mx: f32, my: f32) {
        let dt = dt_in.clamp(0.0, 1.0 / 25.0);
        self.sfx_left = 22;
        self.gore_ev.clear();
        if self.paused {
            self.build_render();
            return;
        }
        self.time += dt;
        // трупы прошлого кадра — до сетки, иначе индексы протухают
        if self.enemies.iter().any(|e| e.dead) {
            self.enemies.retain(|e| !e.dead);
        }
        self.build_grid();
        self.update_player(dt, input, mx, my);
        if self.boom_pending {
            self.boom_pending = false;
            let (px, py) = (self.px, self.py);
            self.explode(px, py, 520.0, 240.0, (1.0, 0.45, 0.12), 1.6);
        }
        self.spawn_logic(dt);
        self.update_enemies(dt);
        self.build_grid();
        self.update_bullets(dt);
        // события крови
        let evs = std::mem::take(&mut self.gore_ev);
        for ev in evs.iter() {
            self.gore(*ev);
        }
        self.gore_ev = evs;
        self.gore_ev.clear();
        self.update_particles(dt);
        self.update_camera(dt);
        self.build_render();
        self.write_hud();
    }

    fn write_hud(&mut self) {
        let alive = self.enemies.len() as f32;
        let pop = self.pop_target(self.wave as f32) as f32;
        let h = &mut self.hud_arr;
        h[0] = self.hp;
        h[1] = self.max_hp;
        h[2] = self.rage;
        h[3] = self.wave as f32;
        h[4] = self.kills as f32;
        h[5] = self.score;
        h[6] = self.combo as f32;
        h[7] = self.combot;
        h[8] = alive;
        h[9] = if self.gameover { 1.0 } else { 0.0 };
        h[10] = self.wave_kills as f32;
        h[11] = self.wave_target as f32;
        h[12] = 1.0 - (self.dash_cd / 1.8).clamp(0.0, 1.0);
        h[13] = self.weapon as f32;
        h[14] = if self.rage_t > 0.0 { 1.0 } else { 0.0 };
        h[15] = self.rage_t;
        h[16] = self.max_enemies as f32;
        h[17] = self.bullets.len() as f32;
        h[18] = self.parts.len() as f32;
        h[19] = self.wave_gap.max(0.0);
        h[24] = pop;
        h[25] = self.wave_time;
        h[20] = self.paused as i32 as f32;
        h[21] = self.best_wave as f32;
        h[22] = self.wave as f32;
        h[23] = self.time;
    }
}

// ─────────────────────────── рендер (3D) ───────────────────────────

const TAU: f32 = core::f32::consts::TAU;

#[inline]
fn norm3(a: [f32; 3]) -> [f32; 3] {
    let l = (a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        .sqrt()
        .max(0.000001);
    [a[0] / l, a[1] / l, a[2] / l]
}

impl World {
    /// Ступенчатая анимация: время квантуется по 1/12 секунды — «low-fps»,
    /// как в Megabonk. Возвращает дробную фазу цикла 0..1.
    #[inline]
    fn anim_cycle(&self, seed: f32, speed: f32) -> f32 {
        let t = ((self.time + seed) * 12.0).floor() / 12.0;
        (t * speed).fract()
    }

    pub fn build_render(&mut self) {
        self.rb.clear();
        let t = self.time;
        let px = self.px;
        let py = self.py;

        // ── камни по краю арены
        for i in 0..self.rocks.len() {
            let (x, z, sc, rot) = self.rocks[i];
            render::push_inst(
                &mut self.rb.inst[M_ROCK],
                x,
                -8.0,
                z,
                rot,
                sc,
                0.0,
                0.0,
                0.95,
                0.9,
                0.88,
                1.0,
            );
            render::push_decal(
                &mut self.rb.decal,
                x,
                z,
                52.0 * sc,
                rot,
                T_GLOW as f32,
                0.0,
                0.0,
                0.0,
                0.35,
            );
        }

        // ── лужи крови (на земле)
        for d in self.decals.iter() {
            if d.life <= 0.0 {
                continue;
            }
            let a = (d.life / d.max_life).clamp(0.0, 1.0);
            render::push_decal(
                &mut self.rb.decal,
                d.x,
                d.y,
                d.size * (0.6 + 0.4 * a),
                d.rot,
                T_BLOOD as f32,
                d.r,
                d.g,
                d.b,
                a * 0.85,
            );
        }

        // ── орда
        for i in 0..self.enemies.len() {
            let e = self.enemies[i];
            if e.dead {
                continue;
            }
            let (model, base, amp, spd, bob_amt) = match e.kind {
                K_RUNNER => (M_RUNNER, 16.0, 0.62, 2.4, 2.6),
                K_SWARM => (M_SWARM, 10.0, 0.85, 3.1, 2.2),
                K_BRUTE => (M_BRUTE, 31.0, 0.36, 1.5, 3.2),
                K_SPIT => (M_SPIT, 19.0, 0.45, 1.7, 2.0),
                K_CHARGE => (M_CHARGE, 23.0, 0.70, 2.7, 2.0),
                _ => (M_BOSS, 64.0, 0.30, 1.1, 4.5),
            };
            let scale = (e.size / base).max(0.15);
            let yaw = (py - e.y).atan2(px - e.x);
            let cyc = self.anim_cycle(e.phase * 0.16, spd);
            let bob = (cyc * TAU).sin().abs() * bob_amt * scale;
            let f = e.flash.clamp(0.0, 1.0);
            let r = e.r + (1.0 - e.r) * f;
            let g = e.g + (1.0 - e.g) * f;
            let b = e.b + (1.0 - e.b) * f;
            render::push_inst(
                &mut self.rb.inst[model],
                e.x,
                bob,
                e.y,
                yaw,
                scale,
                cyc,
                amp,
                r,
                g,
                b,
                1.0,
            );
            render::push_decal(
                &mut self.rb.decal,
                e.x,
                e.y,
                e.size * 1.45,
                0.0,
                T_GLOW as f32,
                0.0,
                0.0,
                0.0,
                0.42,
            );
            if e.burn > 0.0 {
                let flick = ((t * 11.0).floor() / 11.0 * 9.0 + e.phase).sin() * 0.5 + 0.5;
                render::push_bil(
                    &mut self.rb.glow,
                    e.x,
                    20.0 + flick * 26.0,
                    e.y,
                    e.size * 1.7,
                    0.0,
                    T_GLOW as f32,
                    1.0,
                    0.42,
                    0.08,
                    0.55,
                );
            }
            if e.elite || e.kind == K_BOSS {
                render::push_bil(
                    &mut self.rb.glow,
                    e.x,
                    12.0,
                    e.y,
                    e.size * 2.4,
                    0.0,
                    T_GLOW as f32,
                    e.r,
                    e.g,
                    e.b,
                    0.32,
                );
            }
            if e.hp < e.max_hp && (e.size > 24.0 || e.elite || e.kind == K_BOSS) {
                // полоска hp висит над моделью (билборд-полоска)
                let frac = (e.hp / e.max_hp).clamp(0.0, 1.0);
                let top = match e.kind {
                    K_BOSS => 300.0,
                    K_BRUTE => 165.0,
                    K_CHARGE => 130.0,
                    K_SPIT => 120.0,
                    _ => 90.0,
                } * scale;
                render::push_bil(
                    &mut self.rb.bil,
                    e.x,
                    top,
                    e.y,
                    e.size * 0.9,
                    0.0,
                    99.0,
                    0.05,
                    0.02,
                    0.02,
                    0.75,
                );
                render::push_bil(
                    &mut self.rb.bil,
                    e.x,
                    top,
                    e.y,
                    e.size * 0.9 * frac,
                    0.0,
                    100.0,
                    1.0,
                    0.2,
                    0.16,
                    0.95,
                );
            }
        }

        // ── игрок
        if !self.gameover {
            let wk = WEAPONS[self.weapon.min(WEAPON_COUNT - 1)].kind;
            let model = if wk == W_SAW {
                M_PLAYER_MELEE
            } else if wk == W_ROCKET || wk == W_BFG {
                M_PLAYER_CANNON
            } else {
                M_PLAYER_GUN
            };
            let speed = (self.pvx * self.pvx + self.pvy * self.pvy).sqrt();
            let moving = speed > 45.0;
            let cyc = self.anim_cycle(0.0, if moving { 2.3 } else { 0.0 });
            let amp = if moving { 0.85 } else { 0.0 };
            let bob = if moving {
                (cyc * TAU).sin().abs() * 3.4
            } else {
                (t * 1.6).sin() * 1.2
            };
            let glowpulse = if self.rage_t > 0.0 { 1.0 } else { 0.0 };
            render::push_decal(
                &mut self.rb.decal,
                px,
                py,
                self.player_r * 1.5,
                0.0,
                T_GLOW as f32,
                0.0,
                0.0,
                0.0,
                0.5,
            );
            render::push_inst(
                &mut self.rb.inst[model],
                px,
                bob,
                py,
                self.aim,
                1.12,
                cyc,
                amp,
                1.0,
                0.97,
                0.94,
                1.0,
            );
            if self.muzzle > 0.05 {
                let m = self.muzzle;
                let mx = px + self.aim.cos() * 46.0;
                let my = py + self.aim.sin() * 46.0;
                render::push_bil(
                    &mut self.rb.glow,
                    mx,
                    58.0,
                    my,
                    34.0 + 46.0 * m,
                    0.0,
                    T_GLOW as f32,
                    1.0,
                    0.86,
                    0.42,
                    m,
                );
            }
            if glowpulse > 0.0 {
                let flick = ((t * 12.0).floor() / 12.0 * 7.0).sin() * 0.5 + 0.5;
                render::push_bil(
                    &mut self.rb.glow,
                    px,
                    30.0 + flick * 40.0,
                    py,
                    120.0,
                    0.0,
                    T_GLOW as f32,
                    1.0,
                    0.3,
                    0.08,
                    0.5,
                );
            }
        }

        // ── пикапы
        for i in 0..self.pickups.len() {
            let p = self.pickups[i];
            let model = if p.kind == 0 {
                M_PICK_HEALTH
            } else {
                M_PICK_RAGE
            };
            let hover = 8.0 + (t * 3.0 + p.phase).sin() * 7.0;
            let (cr, cg, cb) = if p.kind == 0 {
                (1.0, 0.25, 0.35)
            } else {
                (1.0, 0.78, 0.15)
            };
            render::push_inst(
                &mut self.rb.inst[model],
                p.x,
                hover,
                p.y,
                t * 1.4 + p.phase,
                1.0,
                0.0,
                0.0,
                1.0,
                1.0,
                1.0,
                1.0,
            );
            render::push_bil(
                &mut self.rb.glow,
                p.x,
                hover + 22.0,
                p.y,
                62.0,
                0.0,
                T_GLOW as f32,
                cr,
                cg,
                cb,
                0.45,
            );
            render::push_decal(
                &mut self.rb.decal,
                p.x,
                p.y,
                30.0,
                0.0,
                T_GLOW as f32,
                0.0,
                0.0,
                0.0,
                0.35,
            );
        }

        // ── снаряды (трассеры-билборды)
        for i in 0..self.bullets.len() {
            let b = self.bullets[i];
            let (cr, cg, cb, size) = match b.kind {
                B_SMALL => (1.0, 0.88, 0.42, 7.0),
                B_SHOT => (1.0, 0.72, 0.3, 6.0),
                B_ROCKET => (1.0, 0.6, 0.25, 15.0),
                B_FLAME => (1.0, 0.5, 0.12, 17.0),
                B_RAIL => (0.72, 0.95, 1.0, 11.0),
                B_BFG => (0.62, 1.0, 0.35, 40.0),
                B_SPIT => (0.45, 1.0, 0.5, 11.0),
                _ => (1.0, 0.35, 0.35, 20.0),
            };
            let hy = if b.hostile { 34.0 } else { 48.0 };
            render::push_bil(
                &mut self.rb.glow,
                b.x,
                hy,
                b.y,
                size * 2.2,
                0.0,
                T_GLOW as f32,
                cr,
                cg,
                cb,
                0.9,
            );
            render::push_bil(
                &mut self.rb.glow,
                b.x - b.vx * 0.014,
                hy,
                b.y - b.vy * 0.014,
                size * 1.3,
                0.0,
                T_GLOW as f32,
                cr,
                cg,
                cb,
                0.45,
            );
        }

        // ── частицы мяса/искр
        for i in 0..self.parts.len() {
            let p = self.parts[i];
            if p.life <= 0.0 {
                continue;
            }
            let k = (p.life / p.max_life).clamp(0.0, 1.0);
            let a = if p.glow { k } else { (k * 1.7).min(1.0) };
            let y = p.h + p.size * 0.55;
            if p.glow {
                render::push_bil(
                    &mut self.rb.glow,
                    p.x,
                    y,
                    p.y,
                    p.size * 2.4,
                    p.rot,
                    p.tile,
                    p.r,
                    p.g,
                    p.b,
                    a,
                );
            } else {
                render::push_bil(
                    &mut self.rb.bil,
                    p.x,
                    y,
                    p.y,
                    p.size * 1.5,
                    p.rot,
                    p.tile,
                    p.r,
                    p.g,
                    p.b,
                    a,
                );
            }
        }
    }
}

// ─────────────────────────── ABI импортов из JS ───────────────────────────

#[link(wasm_import_module = "env")]
extern "C" {
    fn js_sfx(kind: u32, x: f32, y: f32, gain: f32);
}
