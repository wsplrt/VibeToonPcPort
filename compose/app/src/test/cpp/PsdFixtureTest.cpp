#include <cstdio>
#include "psd/PsdLayerReader.h"
int main(int argc, char** argv) {
    if (argc != 2) { std::fprintf(stderr, "Expected UTF-8 fixture path\n"); return 1; }
    const auto result = vt::readPsdLayers(argv[1]);
    if (!result.ok || result.docWidth != 4800 || result.docHeight != 7000 || result.layers.size() != 72) {
        std::fprintf(stderr, "PSD mismatch: ok=%d error=%s size=%ux%u layers=%zu\n", result.ok, result.error.c_str(), result.docWidth, result.docHeight, result.layers.size());
        return 1;
    }
    std::printf("PSD fixture: 4800x7000, 72 records; individual layer metadata not independently checked\n");
    return 0;
}
