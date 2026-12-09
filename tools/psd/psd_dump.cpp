// PSD SDK output is the subject under test, never the independent reference.
#include <cstdio>
#include <string>
#include "psd/PsdLayerReader.h"

static void quoted(const std::string& s) {
    std::putchar('"');
    for (unsigned char c : s) {
        if (c == '"' || c == '\\') { std::putchar('\\'); std::putchar(c); }
        else if (c < 32) std::printf("\\u%04x", unsigned(c));
        else std::putchar(c);
    }
    std::putchar('"');
}
static std::string utf8(const std::u16string& s) {
    std::string out;
    for (size_t i = 0; i < s.size(); ++i) {
        unsigned cp = s[i];
        if (cp >= 0xd800 && cp <= 0xdbff && i + 1 < s.size() && s[i + 1] >= 0xdc00 && s[i + 1] <= 0xdfff)
            cp = 0x10000 + ((cp - 0xd800) << 10) + (s[++i] - 0xdc00);
        else if (cp >= 0xd800 && cp <= 0xdfff) cp = 0xfffd;
        if (cp < 0x80) out.push_back(static_cast<char>(cp));
        else if (cp < 0x800) { out.push_back(static_cast<char>(0xc0 | (cp >> 6))); out.push_back(static_cast<char>(0x80 | (cp & 63))); }
        else if (cp < 0x10000) { out.push_back(static_cast<char>(0xe0 | (cp >> 12))); out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 63))); out.push_back(static_cast<char>(0x80 | (cp & 63))); }
        else { out.push_back(static_cast<char>(0xf0 | (cp >> 18))); out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 63))); out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 63))); out.push_back(static_cast<char>(0x80 | (cp & 63))); }
    }
    return out;
}
int main(int argc, char** argv) {
    if (argc != 2) { std::fprintf(stderr, "usage: psd_dump <UTF-8 path>\n"); return 2; }
    auto r = vt::readPsdLayers(argv[1]);
    if (!r.ok) { std::fprintf(stderr, "%s\n", r.error.c_str()); return 1; }
    std::printf("{\"origin\":\"psd_sdk readPsdLayers\",\"canvas\":[%u,%u],\"layer_count\":%zu,\"layers\":[", r.docWidth, r.docHeight, r.layers.size());
    for (size_t i = 0; i < r.layers.size(); ++i) {
        const auto& l = r.layers[i];
        if (i) std::putchar(',');
        std::printf("{\"index\":%d,\"name\":", l.id); quoted(utf8(l.name));
        std::printf(",\"bbox\":[%d,%d,%d,%d],\"visible\":%s,\"opacity\":%d,\"blend_mode\":", l.x, l.y, l.x+l.width, l.y+l.height, l.visible ? "true" : "false", static_cast<int>(l.opacity*255.f+0.5f));
        quoted(l.blend); std::printf(",\"kind\":%d,\"parent_id\":%d,\"has_alpha\":%s}", l.kind, l.parentId, l.hasAlphaChannel ? "true" : "false");
    }
    std::puts("]}");
}
