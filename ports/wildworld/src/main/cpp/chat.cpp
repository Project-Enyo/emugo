#include "chat.h"

#include <algorithm>
#include <string.h>
#include <vector>

#include "letters.h"
#include "shapes.h"

namespace chat {
using namespace melonDS;
namespace {
constexpr int END = 8, HIGH = 16; /* the round ends, and a line with them */
constexpr int STARTS[END] = {6, 4, 3, 2, 2, 1, 1, 1}; /* the first pixel of each row in the upper tile of the left end */
/* Where the clock begins: in the DS's columns, and in its rows, usually and above what one has said oneself. */
constexpr int CLOCK_LEFT = 208, CLOCK_TOP = 148, CLOCK_RAISED = 132;
constexpr int OWN_TOP = 170, TALK_TOP = 104, LOWEST = 190;

struct Line {
    int left, right, top; /* with its ends */
    u8 paper;
    u32 palette;
};

struct Screen {
    GPU &gpu;
    bool second; /* engine B */

    const u16 *sprite(int i) const { return reinterpret_cast<const u16 *>(&gpu.OAM[(second ? 0x400 : 0) + i * 8]); }
    u32 control() const { return second ? gpu.GPU2D_B.DispCnt : gpu.GPU2D_A.DispCnt; }
    /* Of a sprite with 16 colors, which is so many tiles wide. */
    u8 pixel(u32 tile, int wide, int x, int y) const {
        const bool in_a_row = control() & 1 << 4;
        const u32 start = tile << (in_a_row ? 5 + (control() >> 20 & 3) : 5);
        const u32 at = start + ((y >> 3) * (in_a_row ? wide : 32) + (x >> 3)) * 32 + (y & 7) * 4 + (x & 7) / 2;
        const u8 two = second ? gpu.ReadVRAM_BOBJ<u8>(0x06600000 + at) : gpu.ReadVRAM_AOBJ<u8>(0x06400000 + at);
        return x & 1 ? two >> 4 : two & 15;
    }
    u16 color(u32 palette, int i) const {
        const u8 *at = &gpu.Palette[(second ? 0x600 : 0x200) + palette * 32 + i * 2];
        return at[0] | at[1] << 8;
    }
};

int left_of(const u16 *s) { return (s[1] & 511) >= 256 ? (s[1] & 511) - 512 : s[1] & 511; }
bool is_there(const u16 *s) { return !(s[0] & 1 << 8) && !(s[0] & 1 << 9) && !(s[0] & 1 << 13) && (s[0] & 255) < screens::HEIGHT; }

/* The color of a round end, or 0. */
u8 end(const Screen &on, const u16 *s) {
    if (!is_there(s) || s[0] >> 14 != 2 || s[1] >> 14 != 0) return 0;
    const u8 paper = on.pixel(s[2] & 0x3FF, 1, END - 1, 0);
    for (int y = 0; paper && y < END; y++)
        for (int x = 0; x < END; x++)
            if (on.pixel(s[2] & 0x3FF, 1, x, y) != (x < STARTS[y] ? 0 : paper)) return 0;
    return paper;
}

void find(const Screen &on, std::vector<Line> &out) {
    out.clear();
    if (!(on.control() & 1 << 12)) return;
    for (int i = 0; i < 128; i++) {
        const u16 *s = on.sprite(i);
        const u8 paper = s[1] & 1 << 12 ? 0 : end(on, s);
        if (!paper) continue;
        Line line{left_of(s), screens::WIDTH * 2, s[0] & 255, paper, u32(s[2] >> 12)};
        for (int k = 0; k < 128; k++) {
            const u16 *o = on.sprite(k);
            if ((o[1] & 1 << 12) && (o[0] & 255) == line.top && left_of(o) >= line.left + END && left_of(o) + END < line.right && end(on, o) == paper)
                line.right = left_of(o) + END;
        }
        if (line.right <= screens::WIDTH) out.push_back(line);
    }
}

/* Its letters, as colors on nothing. */
void read(const Screen &on, const Line &line, std::vector<u8> &out) {
    const int width = line.right - line.left;
    out.assign(width * HIGH, 0);
    constexpr u8 SIZES[3][4][2] = {{{8, 8}, {16, 16}, {32, 32}, {64, 64}}, {{16, 8}, {32, 8}, {32, 16}, {64, 32}}, {{8, 16}, {8, 32}, {16, 32}, {32, 64}}};
    for (int i = 127; i >= 0; i--) {
        const u16 *s = on.sprite(i);
        const int left = left_of(s);
        if (!is_there(s) || (s[0] & 255) != line.top || s[0] >> 14 == 3 || left < line.left + END || left >= line.right - END) continue;
        const auto [w, h] = SIZES[s[0] >> 14][s[1] >> 14];
        for (int y = 0; y < std::min<int>(h, HIGH); y++)
            for (int x = 0; x < w && left + x < line.right; x++)
                if (const u8 color = on.pixel(s[2] & 0x3FF, w / 8, s[1] & 1 << 12 ? w - 1 - x : x, s[1] & 1 << 13 ? h - 1 - y : y))
                    out[y * width + left + x - line.left] = color == line.paper ? 0 : color;
    }
}
}

void show(NDS &nds, screens::Text &text) {
    const bool swapped = nds.GPU.ScreenSwap; /* then engine A has the upper screen */
    const Screen upper{nds.GPU, !swapped}, lower{nds.GPU, swapped};
    static std::vector<Line> lines, own;
    find(upper, lines);
    if (lines.empty()) return;
    find(lower, own);
    int bottom = 0, right = 0;
    for (const Line &l : lines) bottom = std::max(bottom, l.top + HIGH), right = std::max(right, l.right);
    int limit = own.empty() ? LOWEST : OWN_TOP;
    if (right > CLOCK_LEFT) limit = std::min(limit, own.empty() ? CLOCK_TOP : CLOCK_RAISED);
    if (std::any_of(text.shapes.begin(), text.shapes.end(), [](const auto &s) { return s.Lower && s.Kind == shapes::BUBBLE; })) limit = TALK_TOP;
    const int up = std::max(0, bottom - limit);

    for (const Line &line : lines) {
        const int top = line.top - up;
        const u16 color = upper.color(line.palette, line.paper);
        auto add = [&](u8 kind, float left, float width) {
            GLRenderer::sShownShape s{};
            s.Kind = kind;
            s.Lower = true;
            s.Order = 1;
            const float place[] = {left, float(top), width, 0, 0, float(HIGH)};
            std::copy_n(place, 6, s.Place);
            const int clip[] = {0, 0, screens::WIDTH, screens::HEIGHT};
            std::copy_n(clip, 4, s.Clip);
            for (auto &c : s.Colors)
                for (int i = 0; i < 3; i++) c[i] = (color >> i * 5 & 31) / 31.f;
            s.Alpha = s.Light[0] = 1;
            text.shapes.push_back(s);
        };
        add(shapes::END, line.left, END);
        add(shapes::END, line.right, -END);
        add(shapes::FILL, line.left + END - 1, line.right - line.left - END * 2 + 2); /* over their straight sides */

        static std::vector<u8> pixels;
        static std::vector<GLRenderer::sLetter> found;
        read(upper, line, pixels);
        found.clear();
        letters::find(pixels.data(), line.right - line.left, HIGH, found);
        for (const auto &l : found) {
            screens::Letter letter{};
            letter.x = l.X + line.left;
            letter.y = l.Y + top;
            letter.top = letter.y;
            letter.bottom = letter.y + letters::ROWS;
            letter.glyph = l.Glyph;
            letter.lower = true;
            letter.shift = l.Shift;
            letter.layer = screens::INK;
            text.letters.push_back(letter);
        }
    }
}
}
