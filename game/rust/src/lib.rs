//! МЕГА МЕСИЛОВО — ABI для JS-хоста (WebGL2 + WebAudio).
//!
//! Никаких зависимостей: чистый `extern "C"` + один импорт `js_sfx`.
//! Хост один раз в кадр вызывает `vt_frame`, забирает указатели на
//! per-instance буферы и рисует двумя instanced-вызовами.

pub mod render;
pub mod rng;
pub mod sim;

use sim::{World, WEAPON_COUNT};

static mut WORLD: *mut World = core::ptr::null_mut();

#[inline]
fn world() -> &'static mut World {
    unsafe {
        if WORLD.is_null() {
            let b = Box::new(World::new(1));
            WORLD = Box::into_raw(b);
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
        let b = Box::new(World::new(seed));
        WORLD = Box::into_raw(b);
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
    let w = world();
    w.step(dt, input, mx, my);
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
    let mut i = w.weapon as i32 + dir;
    i = ((i % n) + n) % n;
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

/// Бенчмарк: мгновенно вывалить N врагов (используется tools/sim-check.mjs).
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

/// Бенчмарк: смещение до ближайшего врага (для бота в sim-check).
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

#[no_mangle]
pub extern "C" fn vt_inst_ptr() -> *const f32 {
    world().rb.solid.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_inst_len() -> u32 {
    (world().rb.solid.len() / render::INST_STRIDE) as u32
}

#[no_mangle]
pub extern "C" fn vt_glow_ptr() -> *const f32 {
    world().rb.glow.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_glow_len() -> u32 {
    (world().rb.glow.len() / render::INST_STRIDE) as u32
}

#[no_mangle]
pub extern "C" fn vt_cam_ptr() -> *const f32 {
    world().cam_arr.as_ptr()
}

#[no_mangle]
pub extern "C" fn vt_hud_ptr() -> *const f32 {
    world().hud_arr.as_ptr()
}

/// Меняется ли указатель на буфер (перевыделение Vec) — чтобы JS не держал
/// устаревший view. Возвращает 1, если буфер мог переехать.
#[no_mangle]
pub extern "C" fn vt_weapon_count() -> u32 {
    WEAPON_COUNT as u32
}
