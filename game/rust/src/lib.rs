//! МЕГА МЕСИЛОВО — ABI для JS-хоста (WebGL2 3D + WebAudio).
//!
//! Никаких зависимостей: чистый `extern "C"` + один импорт `js_sfx`.
//! Ядро отдаёт хосту:
//!   * меши (позиции/нормали/UV/каналы анимации) — грузятся один раз;
//!   * матрицу view-projection камеры;
//!   * per-instance буферы моделей, билборды частиц и наземные декали.
//! Вся математика и вся анимация — здесь; JS только рисует.

pub mod mesh;
pub mod render;
pub mod rng;
pub mod sim;

use mesh::MODEL_COUNT;
use sim::{World, WEAPON_COUNT};

static mut WORLD: *mut World = core::ptr::null_mut();

#[inline]
fn world() -> &'static mut World {
    unsafe {
        if WORLD.is_null() {
            WORLD = Box::into_raw(Box::new(World::new(1)));
        }
        &mut *WORLD
    }
}

#[no_mangle]
pub extern "C" fn vt_init(seed: u32) {
    unsafe {
        if !WORLD.is_null() {
            drop(Box::from_raw(WORLD));
        }
        WORLD = Box::into_raw(Box::new(World::new(seed)));
    }
}

#[no_mangle]
pub extern "C" fn vt_restart(seed: u32) {
    let w = world();
    w.seed = seed;
    w.reset();
}

#[no_mangle]
pub extern "C" fn vt_resize(w: f32, h: f32) {
    let wd = world();
    wd.vw = w.max(1.0);
    wd.vh = h.max(1.0);
}

#[no_mangle]
pub extern "C" fn vt_step(dt: f32, input: u32, mx: f32, my: f32) {
    world().step(dt, input, mx, my);
}

#[no_mangle]
pub extern "C" fn vt_set_weapon(i: u32) {
    let w = world();
    let i = (i as usize).min(WEAPON_COUNT - 1);
    if i != w.weapon {
        w.weapon = i;
        w.fire_cd = w.fire_cd.max(0.02);
    }
}

#[no_mangle]
pub extern "C" fn vt_cycle_weapon(dir: i32) {
    let w = world();
    let n = WEAPON_COUNT as i32;
    let i = (((w.weapon as i32 + dir) % n) + n) % n;
    w.weapon = i as usize;
    w.fire_cd = w.fire_cd.max(0.02);
}

#[no_mangle]
pub extern "C" fn vt_toggle_pause() {
    let w = world();
    w.paused = !w.paused;
}

#[no_mangle]
pub extern "C" fn vt_set_max_enemies(n: u32) {
    world().max_enemies = (n as usize).clamp(200, 6000);
}

#[no_mangle]
pub extern "C" fn vt_weapon_count() -> u32 {
    WEAPON_COUNT as u32
}

// ─────────────────────────── меши (грузятся один раз) ───────────────────────────

#[no_mangle]
pub extern "C" fn vt_mesh_count() -> u32 {
    MODEL_COUNT as u32
}

#[no_mangle]
pub extern "C" fn vt_mesh_verts_ptr(i: u32) -> *const f32 {
    let w = world();
    let i = (i as usize).min(MODEL_COUNT - 1);
    w.meshes[i].verts.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_mesh_verts_len(i: u32) -> u32 {
    let w = world();
    let i = (i as usize).min(MODEL_COUNT - 1);
    (w.meshes[i].verts.len() / mesh::VSTRIDE) as u32
}

#[no_mangle]
pub extern "C" fn vt_mesh_idx_ptr(i: u32) -> *const u16 {
    let w = world();
    let i = (i as usize).min(MODEL_COUNT - 1);
    w.meshes[i].idx.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_mesh_idx_len(i: u32) -> u32 {
    let w = world();
    let i = (i as usize).min(MODEL_COUNT - 1);
    w.meshes[i].idx.len() as u32
}

// ─────────────────────────── кадр ───────────────────────────

#[no_mangle]
pub extern "C" fn vt_vp_ptr() -> *const f32 {
    world().vp_arr.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_inst_ptr(model: u32) -> *const f32 {
    let w = world();
    w.rb.inst[(model as usize).min(MODEL_COUNT - 1)].as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_inst_len(model: u32) -> u32 {
    let w = world();
    (w.rb.inst[(model as usize).min(MODEL_COUNT - 1)].len() / render::INST_STRIDE) as u32
}

#[no_mangle]
pub extern "C" fn vt_bil_ptr() -> *const f32 {
    world().rb.bil.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_bil_len() -> u32 {
    (world().rb.bil.len() / render::BIL_STRIDE) as u32
}

#[no_mangle]
pub extern "C" fn vt_glow_ptr() -> *const f32 {
    world().rb.glow.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_glow_len() -> u32 {
    (world().rb.glow.len() / render::BIL_STRIDE) as u32
}

#[no_mangle]
pub extern "C" fn vt_decal_ptr() -> *const f32 {
    world().rb.decal.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_decal_len() -> u32 {
    (world().rb.decal.len() / render::DECAL_STRIDE) as u32
}

#[no_mangle]
pub extern "C" fn vt_cam_ptr() -> *const f32 {
    world().cam_arr.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_hud_ptr() -> *const f32 {
    world().hud_arr.as_ptr()
}

// ─────────────────────────── отладочные крючки (тесты/бенчи) ───────────────────────────

#[no_mangle]
pub extern "C" fn vt_dev_spawn(n: u32) {
    world().dev_spawn(n);
}

#[no_mangle]
pub extern "C" fn vt_dev_set_wave(w: u32) {
    let wd = world();
    wd.wave = w.max(1);
    wd.best_wave = wd.best_wave.max(wd.wave);
}

#[no_mangle]
pub extern "C" fn vt_dev_far_dx() -> f32 {
    let w = world();
    let mut best = -1.0f32;
    let mut bx = 0.0;
    for e in w.enemies.iter() {
        if e.dead {
            continue;
        }
        let d = ((e.x - w.px).powi(2) + (e.y - w.py).powi(2)).sqrt();
        if d <= 900.0 && d > best {
            best = d;
            bx = e.x - w.px;
        }
    }
    bx
}

#[no_mangle]
pub extern "C" fn vt_dev_far_dy() -> f32 {
    let w = world();
    let mut best = -1.0f32;
    let mut by = 0.0;
    for e in w.enemies.iter() {
        if e.dead {
            continue;
        }
        let d = ((e.x - w.px).powi(2) + (e.y - w.py).powi(2)).sqrt();
        if d <= 900.0 && d > best {
            best = d;
            by = e.y - w.py;
        }
    }
    by
}

#[no_mangle]
pub extern "C" fn vt_dev_aim() -> f32 {
    world().aim
}

#[no_mangle]
pub extern "C" fn vt_dev_nearest_dx() -> f32 {
    let w = world();
    let mut best = f32::MAX;
    let mut bx = 0.0;
    for e in w.enemies.iter() {
        if e.dead {
            continue;
        }
        let d = (e.x - w.px).powi(2) + (e.y - w.py).powi(2);
        if d < best {
            best = d;
            bx = e.x - w.px;
        }
    }
    bx
}

#[no_mangle]
pub extern "C" fn vt_dev_nearest_dy() -> f32 {
    let w = world();
    let mut best = f32::MAX;
    let mut by = 0.0;
    for e in w.enemies.iter() {
        if e.dead {
            continue;
        }
        let d = (e.x - w.px).powi(2) + (e.y - w.py).powi(2);
        if d < best {
            best = d;
            by = e.y - w.py;
        }
    }
    by
}
