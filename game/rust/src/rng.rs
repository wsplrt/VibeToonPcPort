//! Tiny xorshift64* PRNG — детерминированный, без зависимостей.

pub struct Rng(u64);

impl Rng {
    pub fn new(seed: u64) -> Self {
        Rng(seed.wrapping_mul(0x9E3779B97F4A7C15) | 1)
    }

    #[inline]
    pub fn next_u32(&mut self) -> u32 {
        let mut x = self.0;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.0 = x;
        (x.wrapping_mul(0x2545F4914F6CDD1D) >> 32) as u32
    }

    /// [0, 1)
    #[inline]
    pub fn f(&mut self) -> f32 {
        (self.next_u32() >> 8) as f32 * (1.0 / 16777216.0)
    }

    #[inline]
    pub fn range(&mut self, a: f32, b: f32) -> f32 {
        a + (b - a) * self.f()
    }

    /// [-1, 1)
    #[inline]
    pub fn sym(&mut self) -> f32 {
        self.f() * 2.0 - 1.0
    }

    #[inline]
    pub fn irange(&mut self, a: u32, b: u32) -> u32 {
        if b <= a {
            a
        } else {
            a + self.next_u32() % (b - a)
        }
    }

    #[inline]
    pub fn b(&mut self) -> bool {
        self.next_u32() & 1 == 1
    }

    /// Нормальное распределение (Box-Muller lite, приближение).
    #[inline]
    pub fn gauss(&mut self) -> f32 {
        (self.sym() + self.sym() + self.sym()) * 0.57735
    }
}
