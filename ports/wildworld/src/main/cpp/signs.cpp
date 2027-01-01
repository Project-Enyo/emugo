#include "signs.h"

#include <math.h>

#include <algorithm>
#include <map>

namespace signs {
namespace {
enum Kind {
    TINTED, /* two colors, which differ: red is where the first one is, green the second one on it, blue the first one again */
    ALONE,  /* nothing else is there */
    ON_TOP, /* of something else, and round */
    WITHIN, /* one color */
    AROUND, /* it has something else on it, which stays */
    WHOLE,  /* all of it, and what is around it goes on */
};
struct Sign {
    const char *name;
    int width, height;
    struct { int x, y, w, h; } known; /* the part that is always the same */
    Kind kind;
    uint64_t start, all; /* of the first pixels there, and of all */
};
constexpr int START = 8;
/* Made out of the game's pictures. */
constexpr Sign SIGNS[] = {/*TABLE*/
    {"tab_down", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0x6AF2763B52128198ull},
    {"tab_house", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0xAF2FB705D460347Aull},
    {"tab_talk", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0xDB3BB1CDDA4C3C42ull},
    {"tab_bug", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0xABED6ABDCAC4AEE4ull},
    {"tab_fish", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0xDCB6AD6E7DB5FF6Full},
    {"tab_design", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0x159C3CB86528DAD1ull},
    {"tab_bag", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0x205B9E651A2D0917ull},
    {"tab_heart", 24, 16, {0, 0, 24, 16}, TINTED, 0x56AA11BB1F634055ull, 0x398426C6C86B779Eull},
    {"letter", 16, 14, {0, 0, 16, 14}, ALONE, 0x6FB95B598BFC66B4ull, 0x87BACFF7D8436022ull},
    {"letter_gift", 16, 14, {0, 0, 16, 14}, ALONE, 0x6FB95B598BFC66B4ull, 0x768F0B1A4C91C32Eull},
    {"pin", 8, 12, {0, 0, 8, 12}, ALONE, 0x72F3F002F66D57A6ull, 0xEDBB9073B5825004ull},
    {"bar", 160, 16, {0, 0, 160, 16}, ALONE, 0xF51D15D1AA0C2DFEull, 0x04B5C283DDA7F8F8ull},
    {"button_y", 11, 11, {2, 2, 7, 7}, ON_TOP, 0x9AC6829AF4A3EBBAull, 0x2F5EA62B84F18546ull},
    {"button_x", 11, 11, {2, 2, 7, 7}, ON_TOP, 0x9AC6829AF4A3EBBAull, 0xE288A55BF212F98Eull},
    {"pocket_bubble", 106, 53, {83, 42, 23, 9}, AROUND, 0x4D2CDAECF686DBEDull, 0xD3C4CEE1304240CFull},
    {"pocket_money", 92, 32, {40, 23, 52, 9}, AROUND, 0xC35F68680C09CC37ull, 0x8BD787B186A80A5Cull},
    {"hand", 14, 13, {0, 0, 14, 13}, ALONE, 0xD5326663B06B9021ull, 0x87A91A2D5D9D4042ull},
    {"hand_shadow", 14, 13, {0, 0, 14, 13}, ALONE, 0xD5326663B06B9021ull, 0x34C75760133F42C3ull},
    {"mood_note", 11, 11, {0, 0, 11, 11}, WITHIN, 0x776598084A577BA5ull, 0x2820ADF10871D1F5ull},
    {"mood_drop", 9, 12, {0, 0, 9, 12}, WITHIN, 0x776598084A577BA5ull, 0xFB549CB0A21C4003ull},
    {"hand_right", 14, 13, {0, 0, 14, 13}, ALONE, 0xB752BBECF31757A3ull, 0x9C27D1B157E994E5ull},
    {"hand_shadow_right", 14, 13, {0, 0, 14, 13}, ALONE, 0xA8E7A23EE8868EA7ull, 0x22F498CCCBA0E67Bull},
    {"badge_r", 8, 8, {0, 0, 8, 8}, TINTED, 0x750A5CC6BC259D48ull, 0xABFB6B058705F546ull},
    {"badge_l", 8, 8, {0, 0, 8, 8}, TINTED, 0x750A5CC6BC259D48ull, 0xE9731A591436AB50ull},
    {"curl", 62, 8, {0, 0, 62, 8}, WITHIN, 0x5F8205CBAF2B070Full, 0x15C2BD3AC784C3D5ull},
    {"bank_star", 16, 16, {0, 0, 16, 16}, ALONE, 0x36CF1F9596CBA2F1ull, 0x1D7B673EE02B3155ull},
    {"bank_star_on", 16, 16, {0, 0, 16, 16}, ALONE, 0xB67DA4278820331Bull, 0x24D162D2628343B0ull},
    {"bank_accent", 16, 16, {0, 0, 16, 16}, ALONE, 0x1AA84131174EAA72ull, 0xCE0E4FCB3981CAEFull},
    {"bank_accent_on", 16, 16, {0, 0, 16, 16}, ALONE, 0xA0E08BF21C7027E2ull, 0x5A7D36A4F2DBF35Eull},
    {"bank_number_on", 16, 16, {0, 0, 16, 16}, ALONE, 0xB67DA4278820331Bull, 0xFDBDA4B83B52274Eull},
    {"bank_number", 16, 16, {0, 0, 16, 16}, ALONE, 0x36CF1F9596CBA2F1ull, 0x9BAF8573A33D38FCull},
    {"coins", 77, 22, {0, 0, 77, 22}, ALONE, 0xD5326663B06B9021ull, 0xEAEF0223D25645C4ull},
    {"player_m0", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0x736316F8682482A8ull},
    {"player_m1", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0xCD6262FE5A40E696ull},
    {"player_m2", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0xBF865736F52F7189ull},
    {"player_m3", 80, 80, {16, 14, 48, 50}, ON_TOP, 0xD8E823D80C5FB7B7ull, 0x13A1B1097D6AD29Eull},
    {"player_m4", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x3894C581DD987DEAull, 0x8CFA94318466131Bull},
    {"player_m5", 80, 80, {16, 14, 48, 50}, ON_TOP, 0xA20514C7452FE4F8ull, 0x37A5A364FED81291ull},
    {"player_m6", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0xBEB23A8BF4E5AC53ull},
    {"player_m7", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0x5A4D425F2B292782ull},
    {"player_w0", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0x24B9A34DCD02427Eull},
    {"player_w1", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0xEC6E6CB8E7A0CE7Dull},
    {"player_w2", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0x0BCC0D5730E1A9DEull},
    {"player_w3", 80, 80, {16, 14, 48, 50}, ON_TOP, 0xD8E823D80C5FB7B7ull, 0x753DDD59D2DD0D1Dull},
    {"player_w4", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x3894C581DD987DEAull, 0xD418B96A78D1A237ull},
    {"player_w5", 80, 80, {16, 14, 48, 50}, ON_TOP, 0xA20514C7452FE4F8ull, 0x5DC119E7EAE5CB42ull},
    {"player_w6", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0x7D935CD1495C33C4ull},
    {"player_w7", 80, 80, {16, 14, 48, 50}, ON_TOP, 0x1E4DFE32E451645Eull, 0x5D37987F7731C86Eull},
    {"chat_tail", 30, 13, {0, 6, 30, 7}, WHOLE, 0xC95F585B29737AD3ull, 0x1DC35703CC4B13CDull},
    /*END*/
};
/* What those with something on them are made of: what is around them, their own, their shadow's, and what is on their own. */
/* In the middle of the money's is a bag, on a disc. */
constexpr struct { float x, y, r; } DISC = {25, 15, 8.4f};
constexpr int COLORS[][4][3] = {{{248, 144, 0}, {248, 248, 248}, {144, 24, 160}, {248, 248, 248}},
                                {{248, 144, 0}, {192, 240, 248}, {144, 24, 160}, {96, 192, 248}}};

struct Art {
    std::vector<uint8_t> pixels;
    int width, height;
};
std::map<std::string, Art> arts;

int part(uint32_t color, int i) { return color >> (i * 8) & 255; }

/* Of so many pixels, row by row. Tinted ones are numbered in the order in which they come. */
uint64_t hash(const uint32_t *from, int stride, int w, int count, bool tinted) {
    uint64_t out = 0xCBF29CE484222325;
    uint32_t seen[4];
    int colors = 0;
    for (int i = 0; i < count; i++) {
        const uint32_t p = from[i / w * stride + i % w];
        uint32_t value = p >> 24 == 255 ? p & 0xFFFFFF : 0xFFFFFFFF;
        if (tinted) {
            int k = 0;
            while (k < colors && seen[k] != value) k++;
            if (k == 4) return 0;
            if (k == colors) seen[colors++] = value;
            value = k;
        }
        out = (out ^ value) * 0x100000001B3;
        out ^= out >> 29;
    }
    return out;
}

/* Something else than a mix of the first three colors, or of the second and the last one. */
bool is_other(uint32_t color, const int (&colors)[4][3]) {
    if (color >> 24 != 255) return true;
    constexpr int STEPS = 8, FAR = 30;
    for (int a = 0; a <= STEPS; a++)
        for (int b = 0; a + b <= STEPS; b++) {
            int most = 0;
            for (int k = 0; k < 3; k++)
                most = std::max(most, std::abs((colors[0][k] * a + colors[1][k] * b + colors[2][k] * (STEPS - a - b)) / STEPS - part(color, k)));
            if (most < FAR) return false;
        }
    for (int a = 0; a <= STEPS; a++) {
        int most = 0;
        for (int k = 0; k < 3; k++) most = std::max(most, std::abs((colors[1][k] * a + colors[3][k] * (STEPS - a)) / STEPS - part(color, k)));
        if (most < FAR) return false;
    }
    return true;
}

void draw(std::vector<uint32_t> &out, const uint32_t *from, int width, int height, int size, const Sign &sign, const Art &art, int left, int top) {
    uint32_t tint[2] = {};
    if (sign.kind == TINTED) {
        /* The corner is empty, and the edge is of the first color. */
        for (int i = 0; i < sign.width * sign.height; i++) {
            const uint32_t p = from[(top + i / sign.width) * width + left + i % sign.width];
            if (p >> 24 != 255) continue;
            if (!tint[0]) tint[0] = p;
            else if (p != tint[0]) {
                tint[1] = p;
                break;
            }
        }
    }
    std::vector<uint8_t> other;
    if (sign.kind == AROUND) {
        const bool money = sign.name == std::string("pocket_money");
        const auto &colors = COLORS[money];
        std::vector<uint8_t> there(sign.width * sign.height);
        for (int i = 0; i < int(there.size()); i++)
            there[i] = is_other(from[(top + i / sign.width) * width + left + i % sign.width], colors) ||
                       (money && hypotf(i % sign.width + 0.5f - DISC.x, i / sign.width + 0.5f - DISC.y) < DISC.r);
        /* So does what is in the middle of that. */
        std::vector<uint8_t> outside(there.size());
        std::vector<int> next;
        auto reach = [&](int x, int y) {
            if (x < 0 || y < 0 || x >= sign.width || y >= sign.height) return;
            const int i = y * sign.width + x;
            if (there[i] || outside[i]) return;
            outside[i] = 1;
            next.push_back(i);
        };
        for (int x = 0; x < sign.width; x++) reach(x, 0), reach(x, sign.height - 1);
        while (!next.empty()) {
            const int x = next.back() % sign.width, y = next.back() / sign.width;
            next.pop_back();
            reach(x - 1, y), reach(x + 1, y), reach(x, y - 1), reach(x, y + 1);
        }
        for (size_t i = 0; i < there.size(); i++) there[i] = !outside[i];
        other = there;
        for (int i = 0; i < int(there.size()); i++)
            for (int k = 0; k < 9 && there[i]; k++) {
                const int x = i % sign.width + k % 3 - 1, y = i / sign.width + k / 3 - 1;
                if (x >= 0 && y >= 0 && x < sign.width && y < sign.height) other[y * sign.width + x] = 1;
            }
    }
    const int edge = sign.kind == TINTED || sign.kind == ALONE ? size : 0, wide = sign.width * size, high = sign.height * size;
    const float step_x = float(art.width) / wide, step_y = float(art.height) / high;
    for (int y = -edge; y < high + edge; y++)
        for (int x = -edge; x < wide + edge; x++) {
            const int ox = left * size + x, oy = top * size + y;
            if (ox < 0 || oy < 0 || ox >= width * size || oy >= height * size) continue;
            uint32_t &to = out[size_t(oy) * width * size + ox];
            if (edge) to = 0;
            if (x < 0 || y < 0 || x >= wide || y >= high) continue;
            if (!other.empty() && other[y / size * sign.width + x / size]) continue;
            /* the mean of what it covers */
            float sum[4] = {}, all = 0;
            const float x0 = x * step_x, x1 = x0 + step_x, y0 = y * step_y, y1 = y0 + step_y;
            for (int ay = int(y0); ay < std::min(int(ceilf(y1)), art.height); ay++)
                for (int ax = int(x0); ax < std::min(int(ceilf(x1)), art.width); ax++) {
                    const float much = (std::min(ax + 1.f, x1) - std::max(float(ax), x0)) * (std::min(ay + 1.f, y1) - std::max(float(ay), y0));
                    if (much <= 0) continue;
                    all += much;
                    for (int k = 0; k < 4; k++) sum[k] += art.pixels[(size_t(ay) * art.width + ax) * 4 + k] * much;
                }
            if (all <= 0) continue;
            float color[4];
            for (int k = 0; k < 4; k++) color[k] = sum[k] / all;
            if (sign.kind == TINTED) {
                const float whole = color[0] / 255, rim = std::min(color[1] / 255, whole), fill = std::min(color[2] / 255, whole);
                for (int k = 0; k < 3; k++) {
                    const float mixed = part(tint[0], k) * (whole - rim) + part(tint[1], k) * rim;
                    color[k] = mixed * (1 - fill) + part(tint[0], k) * whole * fill;
                }
                color[3] = whole * 255;
            }
            uint32_t mixed = 0;
            for (int k = 0; k < 4; k++) mixed |= uint32_t(std::min(color[k] + part(to, k) * (1 - color[3] / 255) + 0.5f, 255.f)) << (k * 8);
            to = mixed;
        }
}
}

std::vector<std::string> names() {
    std::vector<std::string> out;
    for (const Sign &s : SIGNS) out.push_back(s.name);
    return out;
}

void add(const std::string &name, const uint8_t *pixels, int width, int height) {
    if (width > 0 && height > 0) arts[name] = {{pixels, pixels + size_t(width) * height * 4}, width, height};
}

std::vector<Found> find(const uint32_t *from, int width, int height) {
    std::vector<Found> out;
    if (arts.empty()) return out;
    for (bool tinted : {false, true}) {
        if (tinted && height > 64) break; /* those are sprites */
        for (int y = 0; y < height; y++)
            for (int x = 0; x < width; x++) {
                const uint32_t *start = &from[y * width + x];
                const uint64_t first = x + START <= width ? hash(start, width, START, START, tinted) : 0;
                for (int i = 0; i < int(std::size(SIGNS)); i++) {
                    const Sign &s = SIGNS[i];
                    if ((s.kind == TINTED) != tinted || (s.known.w >= START && s.start != first)) continue;
                    const int left = x - s.known.x, top = y - s.known.y;
                    if (left < 0 || top < 0 || left + s.width > width || top + s.height > height) continue;
                    if (hash(start, width, s.known.w, s.known.w * s.known.h, tinted) == s.all && arts.count(s.name)) out.push_back({i, left, top});
                }
            }
    }
    return out;
}

void remove(uint32_t *pixels, int width, int height, const std::vector<Found> &all) {
    for (const Found &f : all) {
        const Sign &s = SIGNS[f.sign];
        if (s.kind != ON_TOP && s.kind != WITHIN) continue;
        /* What is around it goes on to its middle. */
        std::vector<uint8_t> gone(s.width * s.height);
        for (int i = 0; i < int(gone.size()); i++)
            gone[i] = s.kind == WITHIN || hypotf(i % s.width + 0.5f - s.width / 2.f, i / s.width + 0.5f - s.height / 2.f) < s.width / 2.f + 0.6f;
        for (bool any = true; any;) {
            any = false;
            const std::vector<uint8_t> before = gone;
            for (int i = 0; i < int(gone.size()); i++) {
                if (!before[i]) continue;
                for (int k = 0; k < 4; k++) {
                    const int x = i % s.width + (k == 0) - (k == 1), y = i / s.width + (k == 2) - (k == 3), ox = f.x + x, oy = f.y + y;
                    if (ox < 0 || oy < 0 || ox >= width || oy >= height) continue;
                    if (x >= 0 && y >= 0 && x < s.width && y < s.height && before[y * s.width + x]) continue;
                    pixels[(f.y + i / s.width) * width + f.x + i % s.width] = pixels[oy * width + ox];
                    gone[i] = 0;
                    any = true;
                    break;
                }
            }
        }
    }
}

void draw(std::vector<uint32_t> &out, const uint32_t *from, int width, int height, int size, const std::vector<Found> &all) {
    for (const Found &f : all) draw(out, from, width, height, size, SIGNS[f.sign], arts.at(SIGNS[f.sign].name), f.x, f.y);
}
}
