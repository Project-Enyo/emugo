#include "icons.h"

#include <math.h>
#include <string.h>

#include <algorithm>
#include <map>
#include <string_view>
#include <unordered_map>

#include "rom.h"
#include "trace.h"

namespace icons {
namespace {
constexpr int FILES = 21, IN_FILE = 16, ITEMS = FILES * IN_FILE, TILE = 32, WIDE = SIDE + EDGE * 2;

struct Art {
    std::vector<uint8_t> pixels;
    int width, height;
};
std::map<std::string, Art> arts;
std::string tiles[ITEMS]; /* four of them for an item */
std::unordered_map<std::string_view, int> items;

/* Items with the numbers from first to last. Those with a label have a number in their lower right corner, from there on. */
struct Known {
    int first, last;
    const char *name;
    int left = 0, top = 0;
    int figures[2] = {}; /* their colors in the palette */
};
constexpr Known KNOWN[] = {
    {0, 0, "Furniture"}, {1, 1, "Gyroid"}, {2, 2, "Wallpaper"}, {3, 3, "Flooring"}, {4, 4, "Aircheck"},
    {9, 9, "Top"}, {10, 10, "Umbrella"}, {11, 11, "Headwear"}, {12, 12, "Accessory"}, {13, 13, "Shovel"},
    {14, 14, "Golden_Shovel"}, {15, 17, "Axe"}, {18, 18, "Golden_Axe"}, {19, 19, "Fishing_Rod"}, {20, 20, "Golden_Rod"},
    {21, 21, "Net"}, {22, 22, "Golden_Net"}, {23, 23, "Watering_Can"}, {24, 24, "Golden_Watering_Can"},
    {25, 25, "Slingshot"}, {26, 26, "Golden_Slingshot"}, {27, 35, "100_Bells", 10, 9, {13}}, {36, 44, "1,000_Bells", 10, 9, {13}},
    {45, 134, "99k_Bells", 7, 9, {13, 8}}, {135, 135, "Helmet"}, {136, 136, "Apple"}, {137, 137, "Orange"}, {138, 138, "Pear"},
    {139, 139, "Peach"}, {140, 140, "Cherry"}, {142, 142, "Acorn"}, {146, 154, "Turnips", 10, 9, {9}}, {155, 155, "Turnips", 7, 9, {9}},
    {163, 163, "Empty_Can"}, {164, 164, "Boot"}, {165, 165, "Old_Tire"}, {166, 166, "Fossil"}, {167, 167, "Identified_Fossil"},
    {169, 169, "Conch"}, {171, 171, "Coral"}, {172, 172, "Venus_Comb"}, {173, 173, "Scallop_Shell"}, {175, 175, "Cowrie"},
    {176, 176, "Sand_Dollar"}, {179, 180, "Present"}, {181, 181, "Timer"}, {184, 184, "Sapling"}, {185, 185, "Pitfall_Seed"},
    {186, 186, "Cedar_Sapling"}, {188, 188, "Coconut"}, {334, 334, "Party_Popper"},
};

/* Flowers have a picture for each color. */
struct Flowers {
    int first, last;
    const char *name, *colors;
};
constexpr Flowers FLOWERS[] = {
    {302, 307, "Tulips", "Black Orange Pink Purple Red White Yellow"},
    {308, 313, "Pansies", "Blue Orange Purple Red White Yellow"},
    {314, 319, "Cosmos", "Black Orange Pink Red White Yellow"},
    {320, 328, "Roses", "Black Blue Gold Orange Pink Purple Red White Yellow"},
};
struct Color {
    const char *name;
    int parts[3];
};
constexpr Color COLORS[] = {
    {"Black", {60, 40, 45}}, {"Blue", {40, 100, 230}}, {"Gold", {255, 170, 10}}, {"Orange", {245, 120, 20}}, {"Pink", {240, 120, 170}},
    {"Purple", {130, 70, 150}}, {"Red", {215, 25, 25}}, {"White", {240, 240, 240}}, {"Yellow", {240, 225, 70}},
};
constexpr const char *ENDING = "_NH_Inv_Icon";

int part(uint32_t color, int i) { return color >> (i * 8) & 255; }

std::vector<std::string> words(const char *text) {
    std::vector<std::string> out(1);
    for (; *text; text++) {
        if (*text == ' ') out.emplace_back();
        else out.back() += *text;
    }
    return out;
}

/* The color of most of it that is not its outline. */
std::string flower(const Flowers &from, const uint32_t *pixels) {
    std::map<uint32_t, int> much;
    int dark = 0, all = 0;
    for (int i = 0; i < WIDE * WIDE; i++) {
        const uint32_t c = pixels[i];
        if (c >> 24 != 255) continue;
        all++;
        if (std::max({part(c, 0), part(c, 1), part(c, 2)}) < 90) dark++;
        else much[c]++;
    }
    int sum[3] = {}, count = 0;
    const uint32_t most = much.empty() ? 0 : std::max_element(much.begin(), much.end(), [](auto &a, auto &b) { return a.second < b.second; })->first;
    /* with its other shades */
    for (auto [c, n] : much) {
        int far = 0;
        for (int k = 0; k < 3; k++) far += abs(part(c, k) - part(most, k));
        if (far > 150) continue;
        count += n;
        for (int k = 0; k < 3; k++) sum[k] += part(c, k) * n;
    }
    /* Without a color, it is white or black: a grey is nearer to others. */
    if (count && dark * 5 <= all * 3) {
        const int high = std::max({sum[0], sum[1], sum[2]}) / count, low = std::min({sum[0], sum[1], sum[2]}) / count;
        if (high - low < high / 6 && high > 130) return std::string("White_") + from.name;
    }
    std::string best;
    float nearest = 1e9f;
    for (const std::string &name : words(from.colors))
        for (const Color &c : COLORS) {
            if (name != c.name) continue;
            float far = 0;
            for (int k = 0; k < 3; k++) {
                const float d = (dark * 5 > all * 3 || !count ? 50 : float(sum[k]) / count) - c.parts[k];
                far += d * d;
            }
            if (far < nearest) nearest = far, best = name;
        }
    return best + "_" + from.name;
}

/* The DS shows what cannot be taken in one light blue. */
bool is_faded(const uint32_t *pixels) {
    for (int i = 0; i < WIDE * WIDE; i++) {
        const uint32_t c = pixels[i];
        if (c >> 24 == 255 && (part(c, 2) < part(c, 1) + 16 || part(c, 1) < part(c, 0) + 8)) return false;
    }
    return true;
}
}

bool load(const std::vector<uint8_t> &data) {
    items.clear();
    for (int f = 0; f < FILES; f++) {
        const std::string number = std::to_string(f);
        const std::vector<uint8_t> file = rom::unpacked(rom::file(data, "menu/icon/icon" + std::string(2 - number.size(), '0') + number + ".bch"));
        if (file.size() != 4 * IN_FILE * TILE) {
            items.clear();
            return false;
        }
        for (int i = 0; i < IN_FILE; i++) {
            std::string &to = tiles[f * IN_FILE + i];
            to.clear();
            for (int t : {i * 2, i * 2 + 1, i * 2 + IN_FILE * 2, i * 2 + 1 + IN_FILE * 2})
                to.append(reinterpret_cast<const char *>(&file[t * TILE]), TILE);
            if (to.find_first_not_of('\0') != std::string::npos) items.emplace(to, f * IN_FILE + i);
        }
    }
    return true;
}

std::vector<std::string> names() {
    std::vector<std::string> out;
    for (const Known &k : KNOWN) out.push_back(std::string(k.name) + ENDING);
    for (const Flowers &f : FLOWERS)
        for (const std::string &color : words(f.colors)) out.push_back(color + "_" + f.name + ENDING);
    std::sort(out.begin(), out.end());
    out.erase(std::unique(out.begin(), out.end()), out.end());
    return out;
}

void add(const std::string &name, const uint8_t *pixels, int width, int height) {
    if (width > 0 && height > 0) arts[name] = {{pixels, pixels + size_t(width) * height * 4}, width, height};
}

int find(const uint8_t *pixels, int width, int height) {
    if (arts.empty() || items.empty() || width != WIDE || height != WIDE) return -1;
    char packed[4 * TILE] = {};
    for (int y = 0; y < WIDE; y++)
        for (int x = 0; x < WIDE; x++) {
            const int p = pixels[y * WIDE + x], ix = x - EDGE, iy = y - EDGE;
            if (ix < 0 || iy < 0 || ix >= SIDE || iy >= SIDE) {
                if (p) return -1;
                continue;
            }
            packed[((iy >> 3) * 2 + (ix >> 3)) * TILE + (iy & 7) * 4 + (ix & 7) / 2] |= (p & 15) << (ix % 2 * 4);
        }
    const auto there = items.find(std::string_view(packed, sizeof(packed)));
    return there == items.end() ? -1 : there->second;
}

std::vector<uint32_t> draw(int item, const uint32_t *pixels, int size) {
    std::string name;
    const Known *known = nullptr;
    for (const Known &k : KNOWN)
        if (item >= k.first && item <= k.last) known = &k, name = k.name;
    for (const Flowers &f : FLOWERS)
        if (item >= f.first && item <= f.last) name = flower(f, pixels);
    const auto there = arts.find(name + ENDING);
    if (there == arts.end() || is_faded(pixels)) return {};
    const Art &art = there->second;

    const int side = WIDE * size;
    std::vector<uint32_t> out(side * side);
    /* Each pixel gets the mean of what it covers. */
    const float step_x = float(art.width) / side, step_y = float(art.height) / side;
    for (int y = 0; y < side; y++)
        for (int x = 0; x < side; x++) {
            float sum[4] = {}, all = 0;
            const float x0 = x * step_x, x1 = x0 + step_x, y0 = y * step_y, y1 = y0 + step_y;
            for (int ay = int(y0); ay < std::min(int(ceilf(y1)), art.height); ay++)
                for (int ax = int(x0); ax < std::min(int(ceilf(x1)), art.width); ax++) {
                    const float much = (std::min(ax + 1.f, x1) - std::max(float(ax), x0)) * (std::min(ay + 1.f, y1) - std::max(float(ay), y0));
                    if (much <= 0) continue;
                    all += much;
                    for (int k = 0; k < 4; k++) sum[k] += art.pixels[(size_t(ay) * art.width + ax) * 4 + k] * much;
                }
            uint32_t &to = out[y * side + x];
            for (int k = 0; k < 4 && all > 0; k++) to |= uint32_t(sum[k] / all + 0.5f) << (k * 8);
        }
    if (!known || !known->left) return out;

    /* The number is the DS's, on a dark label. */
    const std::string &from = tiles[item];
    auto at = [&](int x, int y) { return from[((y >> 3) * 2 + (x >> 3)) * TILE + (y & 7) * 4 + (x & 7) / 2] >> (x % 2 * 4) & 15; };
    uint32_t dark = 0;
    for (int y = known->top; y < SIDE && !dark; y++)
        for (int x = known->left; x < SIDE && !dark; x++)
            if (at(x, y) == 15) dark = pixels[(y + EDGE) * WIDE + x + EDGE];
    std::vector<uint32_t> label(WIDE * WIDE);
    for (int y = known->top; y < SIDE; y++)
        for (int x = known->left; x < SIDE; x++) {
            const int p = at(x, y), place = (y + EDGE) * WIDE + x + EDGE;
            const bool within = x >= known->left && y > known->top && y < SIDE - 1;
            label[place] = within && p && (p == known->figures[0] || p == known->figures[1]) ? pixels[place] : dark;
        }
    label = trace::enlarge(label.data(), WIDE, WIDE, size);
    for (size_t i = 0; i < out.size(); i++) {
        const int rest = 255 - part(label[i], 3);
        uint32_t c = 0;
        for (int k = 0; k < 4; k++) c |= uint32_t(std::min(part(label[i], k) + (part(out[i], k) * rest + 127) / 255, 255)) << (k * 8);
        out[i] = c;
    }
    return out;
}
}
