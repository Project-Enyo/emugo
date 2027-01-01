#include "caution.h"

#include <algorithm>
#include <vector>

#include "letters.h"
#include "shapes.h"

namespace caution {
using namespace melonDS;
namespace {
constexpr int COLORS_16 = 3;
/* The figures' pictures are in caution/caution_window.nsbmd, and these are their FNV-1a. */
constexpr u64 RESETTI = 0x69FE5EF9F949537Full, BUTTERFLY = 0xBC1E31FC74AA03FEull;

struct Size {
    int width, height;
    bool operator==(const Size &) const = default;
};
constexpr Size FIGURE = {64, 64}, INSECT = {32, 64}, WORDS = {256, 64};

Size size_of(u32 texture) { return {8 << (texture >> 20 & 7), 8 << (texture >> 23 & 7)}; }

u64 hash(GPU &gpu, u32 texture, Size size) {
    u64 out = 0xCBF29CE484222325;
    for (int i = 0; i < size.width * size.height / 2; i++)
        out = (out ^ gpu.ReadVRAM_Texture<u8>((texture & 0xFFFF) * 8 + i)) * 0x100000001B3;
    return out;
}

/* Where all of a picture is seen, in the DS's pixels. */
bool place(const Polygon &p, Size size, int margin, int out[4]) {
    if (p.NumVertices != 4) return false;
    int u[2] = {1 << 15, 0}, v[2] = {1 << 15, 0};
    out[0] = out[1] = 1 << 15;
    out[2] = out[3] = -(1 << 15);
    for (u32 i = 0; i < 4; i++) {
        const Vertex &c = *p.Vertices[i];
        u[0] = std::min<int>(u[0], c.TexCoords[0] >> 4), u[1] = std::max<int>(u[1], c.TexCoords[0] >> 4);
        v[0] = std::min<int>(v[0], c.TexCoords[1] >> 4), v[1] = std::max<int>(v[1], c.TexCoords[1] >> 4);
        out[0] = std::min(out[0], c.FinalPosition[0] - margin), out[2] = std::max(out[2], c.FinalPosition[0] - margin);
        out[1] = std::min(out[1], c.FinalPosition[1]), out[3] = std::max(out[3], c.FinalPosition[1]);
    }
    return u[0] == 0 && v[0] == 0 && u[1] == size.width && v[1] == size.height;
}

struct Pictures {
    u32 figure = 0, insect = 0, words = 0;
    int figure_at[4], insect_at[4], words_at[4];
};

bool find(NDS &nds, Pictures &out) {
    const GPU3D &gpu = nds.GPU.GPU3D;
    for (u32 i = 0; i < gpu.RenderNumPolygons; i++) {
        const Polygon &p = *gpu.RenderPolygonRAM[i];
        const u32 texture = p.TexParam;
        if ((texture >> 26 & 7) != COLORS_16 || p.NumVertices != 4) continue;
        const Size size = size_of(texture);
        int at[4];
        if (!(size == FIGURE || size == INSECT || size == WORDS) || !place(p, size, gpu.Margin, at)) continue;
        if (size == WORDS) {
            out.words = texture;
            std::copy_n(at, 4, out.words_at);
        } else if (size == FIGURE && !out.figure && hash(nds.GPU, texture, size) == RESETTI) {
            out.figure = texture;
            std::copy_n(at, 4, out.figure_at);
        } else if (size == INSECT && !out.insect && hash(nds.GPU, texture, size) == BUTTERFLY) {
            out.insect = texture;
            std::copy_n(at, 4, out.insect_at);
        }
    }
    return out.figure && out.insect && out.words;
}
}

bool show(NDS &nds, screens::Text &text) {
    const u32 control = nds.GPU.GPU2D_A.DispCnt;
    if ((control >> 16 & 3) != 1 || !(control & 1 << 3) || !(control & 1 << 8)) return false;
    Pictures now;
    if (!screens::has_shapes() || !find(nds, now)) return false;
    const bool lower = !nds.GPU.ScreenSwap;

    std::vector<u8> pixels(WORDS.width * WORDS.height);
    for (size_t i = 0; i < pixels.size(); i += 2) {
        const u8 two = nds.GPU.ReadVRAM_Texture<u8>((now.words & 0xFFFF) * 8 + i / 2);
        pixels[i] = two & 15;
        pixels[i + 1] = two >> 4;
    }
    const u8 paper = pixels[0];
    for (u8 &p : pixels) p = p == paper ? 0 : p == 0 ? 16 : p;
    static std::vector<GLRenderer::sLetter> found;
    found.clear();
    letters::find(pixels.data(), WORDS.width, WORDS.height, found);
    /* Words that are not known stay as the game has drawn them. */
    if (found.empty() && std::any_of(pixels.begin(), pixels.end(), [](u8 p) { return p != 0; })) return false;

    std::erase_if(text.shapes, [&](const auto &s) { return s.Lower == lower; });
    std::erase_if(text.letters, [&](const auto &l) { return l.lower == lower; });
    auto add = [&](u8 kind, int left, int top, int right, int bottom) {
        GLRenderer::sShownShape s{};
        s.Kind = kind;
        s.Lower = lower;
        s.Order = 1;
        const float place[] = {float(left), float(top), float(right - left), 0, 0, float(bottom - top)};
        std::copy_n(place, 6, s.Place);
        const int clip[] = {-screens::WIDTH, 0, screens::WIDTH * 2, screens::HEIGHT};
        std::copy_n(clip, 4, s.Clip);
        /* The game's blue. */
        for (auto &c : s.Colors) c[0] = c[1] = 96 / 255.f, c[2] = 192 / 255.f;
        s.Alpha = s.Light[0] = 1;
        text.shapes.push_back(s);
    };
    add(shapes::FILL, -screens::WIDTH, -screens::HEIGHT, screens::WIDTH * 2, screens::HEIGHT * 2);
    add(shapes::RESETTI, now.figure_at[0], now.figure_at[1], now.figure_at[2], now.figure_at[3]);
    add(shapes::BUTTERFLY, now.insect_at[0], now.insect_at[1], now.insect_at[2], now.insect_at[3]);
    for (const auto &l : found) {
        screens::Letter letter{};
        letter.x = l.X + now.words_at[0];
        letter.y = l.Y + now.words_at[1];
        letter.top = letter.y;
        letter.bottom = letter.y + letters::ROWS;
        letter.glyph = l.Glyph;
        letter.lower = lower;
        letter.shift = l.Shift;
        letter.layer = screens::WHITE;
        text.letters.push_back(letter);
    }
    text.still = true;
    return true;
}
}
