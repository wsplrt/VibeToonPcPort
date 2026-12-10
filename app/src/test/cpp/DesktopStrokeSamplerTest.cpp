#include "desktop/DesktopStrokeSampler.h"
#include <cassert>
#include <cmath>
#include <limits>
#include <random>
#include <vector>
#include <iostream>
using namespace vt::desktopstroke;
int main() {
    std::vector<float> out;
    assert(effectiveStrokePressure(0, 0.f) == 0.f);
    assert(effectiveStrokePressure(0, .25f) == .25f);
    assert(effectiveStrokePressure(1, 0.f) == 1.f);
    assert(effectiveStrokePressure(2, 0.f) == 1.f);
    assert(effectiveStrokePressure(1, .6f) == .6f);
    assert(effectiveStrokePressure(0, std::numeric_limits<float>::quiet_NaN()) == 0.f);
    assert(markerOpacity(0.f,90.f,90.f) == 0.f);
    assert(markerOpacity(.5f,0.f,0.f) == .5f);
    assert(markerOpacity(.5f,90.f,0.f) == .625f);
    assert(markerOpacity(.5f,-90.f,0.f) == .625f);
    assert(markerOpacity(1.f,90.f,90.f) == 1.f);
    for (int x = -90; x <= 90; ++x) for (int y = -90; y <= 90; ++y) {
        float v = markerOpacity(.4f, float(x), float(y));
        assert(std::isfinite(v) && v >= .4f && v <= .5f);
    }
    Sample a{10, 10, 0}, b{30, 10, 1};
    assert(segment(a,b,5,64,64,out));
    // Шаг оттисков — 12% ширины кисти: на 20 px при радиусе 5 это ~34 оттиска
    // (было 8 при шаге 50% — из-за него полупрозрачный мазок шёл «валиком»).
    const std::size_t dabs = out.size() / kStride;
    assert(out.size() % kStride == 0);
    assert(dabs >= 30 && dabs <= 40);
    assert(std::abs(out.front() - (10.f + 20.f / static_cast<float>(dabs))) < .01f);
    assert(out[out.size()-kStride] == 30.f);
    // Давление интерполируется по оттискам: первый — 1/dabs (t=1/steps), последний — 1.0.
    assert(std::abs(out[3] - (1.f / static_cast<float>(dabs))) < .001f && out[out.size()-kStride+3] == 1.f);
    assert(segment(a,a,5,64,64,out) && out.empty());
    assert(segment(a,Sample{10,10,1},5,64,64,out) && out.size()==kStride && out[3]==1);
    assert(segment(Sample{-1000000,10,.5f},Sample{1000000,10,.5f},5,64,64,out));
    assert(!out.empty() && out.size() <= kMaxDabs*kStride && out[0] >= -7 && out[out.size()-kStride] <= 71);
    assert(segment(Sample{-50,-50,1},Sample{-30,-30,1},5,64,64,out) && out.empty());
    assert(segment(Sample{-10,10,1},Sample{10,10,1},5,64,64,out) && !out.empty() && out[0] == -7);
    assert(!segment(a,b,std::numeric_limits<float>::quiet_NaN(),64,64,out) && out.empty());
    assert(!segment(a,Sample{1,1,std::numeric_limits<float>::infinity()},5,64,64,out) && out.empty());
    assert(!segment(a,b,5,0,64,out) && out.empty());
    assert(!segment(Sample{0,0,1},Sample{100000,0,1},.01f,100000,1,out) && out.empty());
    assert(segment(Sample{0,0,1},Sample{16383.5f,0,1},.01f,16384,1,out));
    assert(out.size() <= kMaxDabs*kStride);
    // Taper: радиус берётся из сэмпла и линейно переходит между соседями.
    {
        const Sample tapered{0, 0, 1, 2.0f}, full{20, 0, 1, 8.0f};
        assert(segment(tapered, full, 8, 64, 64, out));
        assert(!out.empty() && out.size() % kStride == 0);
        assert(out[2] > 2.0f && out[2] < 8.0f);                             // первый оттиск уже сужен
        assert(std::abs(out[out.size() - kStride + 2] - 8.0f) < .001f);     // последний — полный радиус
        for (size_t i = kStride; i < out.size(); i += kStride) {
            assert(out[i + 2] >= out[i - kStride + 2] - .001f);             // монотонный рост
        }
        // Нулевой радиус означает «взять радиус отрезка», а не нулевой оттиск.
        assert(segment(Sample{0, 0, 1}, Sample{20, 0, 1}, 6, 64, 64, out));
        assert(!out.empty() && std::abs(out[2] - 6.0f) < .001f);
        // Радиус никогда не уходит в ноль: кончик мазка остаётся видимым.
        assert(segment(Sample{0, 0, 1, 0.0001f}, Sample{20, 0, 1, 0.0001f}, 8, 64, 64, out));
        assert(!out.empty() && out[2] >= 0.35f);
        std::cout << "DesktopStrokeSampler taper tests OK\n";
    }
    std::mt19937 random(20261207);
    std::uniform_real_distribution<float> coord(-1500,1500), opacity(0,1), rad(.5f,100.f);
    for (int caseNo = 0; caseNo < 10000; ++caseNo) {
        Sample p{coord(random),coord(random),opacity(random)}, q{coord(random),coord(random),opacity(random)};
        const float r = rad(random); assert(segment(p,q,r,128,96,out));
        assert(out.size() % kStride == 0 && out.size() <= kMaxDabs*kStride);
        const float margin = r + 2;
        for (size_t i = 0; i < out.size(); i += kStride) {
            assert(std::isfinite(out[i]) && std::isfinite(out[i+1]));
            assert(out[i] >= -margin-.001f && out[i] <= 128+margin+.001f);
            assert(out[i+1] >= -margin-.001f && out[i+1] <= 96+margin+.001f);
            assert(out[i+2] == r && out[i+3] >= 0 && out[i+3] <= 1);
            for (int j = 4; j < kStride; ++j) assert(out[i+j] == 0);
            if (i) assert(std::hypot(out[i]-out[i-kStride],out[i+1]-out[i-kStride+1]) <= std::max(.5f,r*.5f)+.001f);
        }
    }
    std::cout << "DesktopStrokeSampler bounded/clip/pressure tests OK\n";
}
