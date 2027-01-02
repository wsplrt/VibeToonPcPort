//! Нативный прогон симуляции без GPU: ловит паники с нормальными сообщениями
//! и мерит CPU-время кадра.  `cargo run --release --target x86_64-unknown-linux-gnu --bin bench`
use megamesivo::sim::World;

#[no_mangle]
pub extern "C" fn js_sfx(_kind: u32, _x: f32, _y: f32, _gain: f32) {}

fn main() {
    let mut w = World::new(7);
    w.vw = 1600.0;
    w.vh = 900.0;
    w.max_enemies = 3000;
    let dt = 1.0 / 60.0;
    let frames: usize = std::env::args()
        .nth(1)
        .and_then(|s| s.parse().ok())
        .unwrap_or(60 * 240);
    let mut peak = 0usize;
    let mut last_wave = 0u32;
    let mut worst = 0.0f64;
    let t0 = std::time::Instant::now();
    let mut restarts = 0;
    for f in 0..frames {
        if w.gameover {
            restarts += 1;
            w.reset();
            w.step(dt, 0, 0.0, 0.0);
            continue;
        }
        peak = peak.max(w.enemies.len());
        if w.wave != last_wave {
            println!(
                "волна {} на {:.0}с | убийств {} | врагов {} | пик {}",
                w.wave,
                f as f32 / 60.0,
                w.kills,
                w.enemies.len(),
                peak
            );
            last_wave = w.wave;
            peak = w.enemies.len();
        }
        // прицел в ближайшего
        let mut best = f32::MAX;
        let (mut dx, mut dy) = (0.0, 0.0);
        for e in w.enemies.iter() {
            if e.dead {
                continue;
            }
            let d = (e.x - w.px).powi(2) + (e.y - w.py).powi(2);
            if d < best {
                best = d;
                dx = e.x - w.px;
                dy = e.y - w.py;
            }
        }
        let dist = (dx * dx + dy * dy).sqrt().max(1.0);
        let mut input = 16u32 | 4 | if dy > 0.0 { 1 } else { 2 };
        if dist < 200.0 {
            input |= 64;
        }
        if f % 1800 == 0 {
            w.weapon = (w.weapon + 1) % 8;
        }
        if w.rage >= 1.0 {
            input |= 128;
        }
        let a = std::time::Instant::now();
        w.step(dt, input, dx * w.zoom, dy * w.zoom);
        let ms = a.elapsed().as_secs_f64() * 1000.0;
        worst = worst.max(ms);
    }
    let el = t0.elapsed().as_secs_f64();
    println!(
        "готово: {} кадров за {:.2}с (сим {:.0} fps), худший кадр {:.2}ms, рестартов {}, волна {}, убийств {}, врагов {}",
        frames, el, frames as f64 / el, worst, restarts, w.wave, w.kills, w.enemies.len()
    );
}
