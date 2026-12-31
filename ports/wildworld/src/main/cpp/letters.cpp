#include "letters.h"

#include <string.h>

#include <algorithm>
#include <string>

#include "rom.h"

namespace letters {
namespace {
using rom::file, rom::number, rom::unpacked;
std::vector<Glyph> glyphs;
/* By how many pixels the first column begins with; the widest one first. */
std::vector<uint16_t> by_start[ROWS + 1];
std::vector<Shape> drawn;
constexpr int LONGEST_GAP = 14; /* columns between two words of a line */

/* So much of what a letter is off its place in the game is made good by the space before it, at most by these. */
constexpr float PULL = 0.3f, CLOSER = -0.35f, WIDER = 0.5f;
/* What of it is left for the next word. */
constexpr float REST = 0.5f;

constexpr int BASELINE = 13;
/* So many keys make a keyboard, and so many figures the time. */
constexpr size_t KEYS = 20, FIGURES = 3;
/* The languages of the days of the week, as WildWorldActivity has them. */
const char *const LANGUAGES[] = {"_eng", "_ger", "_frn", "_ita", "_spn"};
constexpr int GERMAN = 1;
uint16_t german_dot;
/* The figures of the money are in the inventory's tiles, twice: also two pixels further to the right. */
constexpr int MONEY_TILE = 216, MONEY_COLOR = 14;

/* What is on the keys, row by row from the left. A dot stands for a key that stays as it is: arrows and pictures. */
struct Page {
    int file, top;
    const char16_t *rows[5];
};
constexpr char16_t SAME = u'\1';
const Page PAGES[] = {
    {6, 86, {u"1234567890\u201D\u2019", u"qwertyuiop\1", u"\uE000asdfghjkl\1", u"\uE001zxcvbnm,.\u00B7", u"()!?"}},
    {7, 86, {u"\1\1\1\1-+&@~=\u00D7\u00F7", u"QWERTYUIOP\1", u"\uE000ASDFGHJKL\1", u"\uE001ZXCVBNM<>_", u"[]:;"}},
    {8, 86, {u"àáâäèéêëìíî", u"ïòóôöœùúûüç", u"ñßÀÁÂÄÈÉÊËÌ", u"ÍÎÏÒÓÔÖŒÙÚÛ", u"ÜÇÑ¡¿€¢£"}},
    {9, 94, {u"\1\1\1\1!?-~_/\u02DD", u"@\u201D\u2019,.\u00B7:;+-", u"&[]()<>\u00D7\u00F7="}},
};
/* These say nothing about where a row's baseline is. */
const std::u16string OFF_BASELINE = u"\1,;_~=+-/<>()[]@\u201D\u2019\u00B7\u02DD\u00D7\u00F7qypgjQçÇ¡¿¢£€\uE000\uE001";
/* The keyboard's first tile, and the color of what is on the keys. */
constexpr int KEY_TILE = 490, KEY_COLOR = 1;

int start_of(uint16_t column) { return __builtin_ctz(~(uint32_t(column) >> __builtin_ctz(column))); }

bool is_digit(uint16_t c) { return c >= '0' && c <= '9'; }
bool is_letter(uint16_t c) { return (c | 32) >= 'a' && (c | 32) <= 'z' ? true : c >= 0xC0 && c != 0xD7 && c != 0xF7; }

/* Someone can type these pictures, too: a note, a drop, a star and a heart. Their codes are the ones of the app. */
constexpr uint16_t SIGN = 0xE010;
constexpr int SIGN_WIDTH = 10;
constexpr uint16_t SIGNS[][SIGN_WIDTH] = {
    {0xC00, 0x1E00, 0x1E00, 0x1C00, 0xFF0, 0x30, 0x30, 0x20, 0x20},
    {0, 0x700, 0xC80, 0x1F60, 0x1FF8, 0x1FE0, 0xF80, 0x700},
    {0x40, 0x840, 0x6C0, 0x3E0, 0x1F8, 0x3E0, 0x6C0, 0x840, 0x40},
    {0x1E0, 0x3F0, 0x7F0, 0xFE0, 0x1FC0, 0xFE0, 0x7F0, 0x3F0, 0x1E0},
};
/* The game's font has pictures in these places, which no font of ours has. */
constexpr uint8_t PICTURES[] = {0x81, 0x8D, 0x8F, 0x90, 0x9D};

struct Hit {
    int x, y;
    uint8_t color;
    uint16_t glyph;
};

/* Pictures have dots and dashes, too: a line of text has letters, and not the same thing over and over. */
bool is_text(const Hit *line, size_t count) {
    size_t good = 0;
    bool varied = false, even = true;
    int ink = 0;
    /* One alone is a zero between the figures of a date or a price, which are no letters. */
    if (count == 1 && glyphs[line[0].glyph].code == 'o') return false;
    for (size_t i = 0; i < count; i++) {
        uint16_t code = glyphs[line[i].glyph].code;
        good += is_letter(code) || is_digit(code);
        varied |= line[i].glyph != line[0].glyph;
        ink += glyphs[line[i].glyph].ink;
        /* Spaces leave no ink. */
        const int gap = i ? line[i].x - line[i - 1].x - glyphs[line[i - 1].glyph].width : 0, space = glyphs[0].width + 1;
        even &= gap == 0 || gap == 1 || (gap >= space - 1 && gap % space <= 1);
    }
    /* Someone may type the same letter again and again, though, or all kinds of signs. */
    if (!varied && even) return good && glyphs[line[0].glyph].ink >= 10;
    if (even && good && ink >= 12) return true;
    return varied && good * 2 >= count;
}

/* Whether it is all there is on plain paper: then it is written, whatever it says. */
bool is_written(const Hit *line, size_t count, const uint8_t *pixels, int width, int height) {
    constexpr int TOP = 2, BOTTOM = 14, BESIDE = 2;
    const Hit &first = line[0], &last = line[count - 1];
    const int left = std::max(first.x + glyphs[first.glyph].first - BESIDE, 0);
    const int right = std::min(last.x + glyphs[last.glyph].first + glyphs[last.glyph].columns + BESIDE, width);
    int ink = 0, there = 0, paper = -1;
    bool varied = false;
    for (size_t i = 0; i < count; i++) {
        ink += glyphs[line[i].glyph].ink;
        varied |= line[i].glyph != line[0].glyph;
    }
    /* Dashes in a row are where something can be written. */
    const uint16_t code = glyphs[first.glyph].code;
    if (!varied && count > 2 && (code == '-' || code == '_' || code == '~' || code >= 0x7F)) return false;
    if (count == 1 && ink < 4) return false;
    /* The dot of an amount of money is a sprite of its own, between the figures. */
    if (count == 1 && width < 64 && !is_letter(code) && !is_digit(code) && ink < 10) return false;
    for (int y = std::max(first.y + TOP, 0); y < std::min(first.y + BOTTOM, height); y++)
        for (int x = left; x < right; x++) {
            const int color = pixels[y * width + x];
            if (color == first.color) there++;
            else if (paper < 0) paper = color;
            else if (paper != color) return false;
        }
    return there == ink;
}

/* What is selected has the color of the paper, on a box as high as the line. Finds that box: its first column and the one
 * after its last. */
bool is_selected(const Hit &h, const uint8_t *pixels, int width, int height, int &left, int &right) {
    const Glyph &g = glyphs[h.glyph];
    if (h.y < 1 || h.y + ROWS >= height) return false;
    for (int x = std::max(h.x + g.first, 0); x < std::min(h.x + g.first + g.columns, width); x++) {
        const uint8_t *at = pixels + h.y * width + x, box = *at;
        if (box == h.color || at[(ROWS - 1) * width] != box || at[-width] != h.color || at[ROWS * width] != h.color) continue;
        for (left = x; left > 0 && pixels[h.y * width + left - 1] == box; left--) {}
        for (right = x + 1; right < width && pixels[h.y * width + right] == box; right++) {}
        return true;
    }
    return false;
}

/* all: from the first column on, as many as there are. */
void add(Style style, uint16_t code, int width, const uint16_t *all, int count) {
    Glyph g{};
    g.style = style;
    g.code = code;
    g.width = uint8_t(width);
    int last = count - 1;
    while (g.first < count && !all[g.first]) g.first++;
    while (last >= 0 && !all[last]) last--;
    if (last - g.first >= COLUMNS) return;
    if (last >= 0) {
        g.columns = last - g.first + 1;
        std::copy(all + g.first, all + last + 1, g.bits);
        for (uint16_t bits : g.bits) g.ink += __builtin_popcount(bits);
        if (style != TEXT || !std::count(std::begin(PICTURES), std::end(PICTURES), code))
            by_start[start_of(g.bits[0])].push_back(uint16_t(glyphs.size()));
    } else g.first = 0;
    glyphs.push_back(g);
}

/* The figures of the clock: its fonts have other rows. */
void add_figures(const std::vector<uint8_t> &rom, const std::string &name, const std::string &language, Style style) {
    auto head = file(rom, "font/" + name + "_head" + language + ".bin");
    auto places = unpacked(file(rom, "font/" + name + "_attr" + language + ".bin"));
    auto image = unpacked(file(rom, "font/" + name + "_img" + language + ".bin"));
    const size_t count = number(head, 0, 4);
    const int wide = number(head, 4, 2), high = number(head, 6, 2), bytes = wide / 8;
    if (!count || count > 64 || wide > 16 || high > ROWS || !bytes || image.size() < count * high * bytes ||
        places.size() < count * 4)
        return;
    for (size_t i = 0; i < count; i++) {
        const uint32_t code = number(places, i * 4, 2);
        if (code > 0xFF || !is_digit(code)) continue;
        uint16_t columns[16] = {};
        int bottom = 0;
        for (int y = 0; y < high; y++)
            for (int x = 0; x < wide; x++)
                if (image[(i * high + y) * bytes + x / 8] >> (7 - x % 8) & 1) {
                    columns[x] |= 1 << y;
                    bottom = y;
                }
        for (uint16_t &c : columns) c = bottom < BASELINE ? c << (BASELINE - 1 - bottom) : c >> (bottom - BASELINE + 1);
        add(style, uint16_t(code), number(places, i * 4 + 2, 2), columns, wide);
    }
}

/* The days of the week are in the clock's font, too, in place of letters. */
void add_days(const std::vector<uint8_t> &rom, int language) {
    const std::string name = LANGUAGES[language];
    auto places = unpacked(file(rom, "font/fontC_attr" + name + ".bin")), image = unpacked(file(rom, "font/fontC_img" + name + ".bin"));
    for (size_t i = 0; i < 7; i++) {
        if (places.size() < i * 4 + 4 || image.size() < (i + 1) * ROWS * 2 || number(places, i * 4, 2) != 'a' + i) return;
        uint16_t columns[16] = {};
        for (int y = 0; y < ROWS; y++)
            for (int x = 0; x < 16; x++)
                if (image[(i * ROWS + y) * 2 + x / 8] >> (7 - x % 8) & 1) columns[x] |= 1 << y;
        add(DAY, uint16_t(language * 8 + i), 16, columns, 16);
    }
}

void add_money(const std::vector<uint8_t> &rom) {
    auto tiles = unpacked(file(rom, "menu/inventory/b_itm2.bch"));
    if (tiles.size() < (MONEY_TILE + 20) * 32) return;
    for (int i = 0; i < 10; i++) {
        uint16_t columns[8] = {};
        for (int y = 0; y < ROWS; y++)
            for (int x = 0; x < 8; x++)
                if ((tiles[(MONEY_TILE + i * 2) * 32 + y * 4 + x / 2] >> (x & 1) * 4 & 15) == MONEY_COLOR) columns[x] |= 1 << y;
        int bottom = 0;
        for (uint16_t c : columns) if (c) bottom = std::max(bottom, 31 - __builtin_clz(c));
        for (uint16_t &c : columns) c = bottom < BASELINE ? c << (BASELINE - 1 - bottom) : c >> (bottom - BASELINE + 1);
        add(MONEY, uint16_t('0' + i), 6, columns, 8);
    }
}

/* The pages of the list of friends: a figure is two tiles wide, and its lower half is a row of tiles further on. */
void add_pages(const std::vector<uint8_t> &rom) {
    constexpr int ROW = 32, COLOR = 4;
    auto tiles = unpacked(file(rom, "menu/friend/obj0.bch"));
    if (tiles.size() < (ROW + 8) * 32) return;
    for (int i = 0; i < 4; i++) {
        uint16_t columns[16] = {};
        for (int y = 0; y < ROWS; y++)
            for (int x = 0; x < 16; x++)
                if ((tiles[(i * 2 + x / 8 + y / 8 * ROW) * 32 + y % 8 * 4 + x % 8 / 2] >> (x & 1) * 4 & 15) == COLOR) columns[x] |= 1 << y;
        add(PAGE, uint16_t('1' + i), 16, columns, 16);
    }
}

/* The font with 8 rows, of which the last is the one above the baseline. */
void add_labels(const std::vector<uint8_t> &rom) {
    auto head = file(rom, "font/fontB_head.bin");
    auto places = unpacked(file(rom, "font/fontB_attr.bin")), image = unpacked(file(rom, "font/fontB_img.bin"));
    const size_t count = number(head, 0, 4);
    if (count != 224 || number(head, 4, 2) != 8 || number(head, 6, 2) != 8 || places.size() < count * 4 || image.size() < count * 8)
        return;
    for (size_t i = 1; i < count; i++) {
        uint16_t columns[8] = {};
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++)
                if (image[i * 8 + y] >> (7 - x) & 1) columns[x] |= 1 << (y + BASELINE - 8);
        add(LABEL, uint8_t(number(places, i * 4, 2)), number(places, i * 4 + 2, 2), columns, 8);
    }
}

/* The keys are drawn, not written with a font: their pictures are in the ROM, too. */
void add_keys(const std::vector<uint8_t> &rom) {
    for (const Page &page : PAGES) {
        auto tiles = unpacked(file(rom, "menu/chat2/key" + std::to_string(page.file) + ".bch"));
        auto map = unpacked(file(rom, "menu/chat2/b_key" + std::to_string(page.file) + ".bsc"));
        if (map.size() < 2048) return;
        auto there = [&](int x, int y) {
            const uint32_t entry = number(map, ((y >> 3) * 32 + (x >> 3)) * 2, 2);
            const int tile = int(entry & 0x3FF) - KEY_TILE;
            if (tile < 0 || size_t(tile + 1) * 32 > tiles.size()) return false;
            const int tx = (entry & 0x400 ? 7 - x : x) & 7, ty = (entry & 0x800 ? 7 - y : y) & 7;
            return (tiles[tile * 32 + ty * 4 + tx / 2] >> (tx & 1) * 4 & 15) == KEY_COLOR;
        };
        for (int row = 0; row < 5 && page.rows[row]; row++) {
            const int top = page.top + row * ROWS;
            std::vector<std::pair<int, int>> keys; /* the first column and the one after the last */
            int ends[ROWS] = {}; /* how many end in which row */
            for (int x = 0; x < 256; x++)
                for (int y = 0; y < ROWS; y++)
                    if (there(x, top + y)) {
                        if (keys.empty() || x - keys.back().second >= 3) keys.push_back({x, x});
                        keys.back().second = x + 1;
                        break;
                    }
            const std::u16string text = page.rows[row];
            if (keys.size() < text.size()) return;
            for (size_t i = 0; i < text.size(); i++) {
                if (OFF_BASELINE.find(text[i]) != std::u16string::npos) continue;
                int bottom = -1;
                for (int y = 0; y < ROWS; y++)
                    for (int x = keys[i].first; x < keys[i].second; x++)
                        if (there(x, top + y)) bottom = y;
                if (bottom >= 0) ends[bottom]++;
            }
            const int first = top + int(std::max_element(ends, ends + ROWS) - ends) + 1 - BASELINE;
            for (size_t i = 0; i < text.size(); i++) {
                const int wide = keys[i].second - keys[i].first;
                if (text[i] == SAME || wide > COLUMNS) continue;
                uint16_t columns[COLUMNS] = {};
                for (int x = 0; x < wide; x++)
                    for (int y = 0; y < ROWS; y++)
                        if (there(keys[i].first + x, first + y)) columns[x] |= 1 << y;
                add(KEY, text[i], wide, columns, wide);
            }
        }
    }
}
}

const std::vector<Glyph> &font() { return glyphs; }

void set_shapes(std::vector<Shape> wanted) { drawn = std::move(wanted); }
const std::vector<Shape> &shapes() { return drawn; }

bool load(const std::vector<uint8_t> &rom) {
    glyphs.clear();
    for (auto &list : by_start) list.clear();
    auto head = file(rom, "font/fontA_head.bin");
    auto places = unpacked(file(rom, "font/fontA_attr.bin")), image = unpacked(file(rom, "font/fontA_img.bin"));
    size_t count = number(head, 0, 4);
    /* The Japanese game has other letters. */
    if (count != 224 || number(head, 4, 2) != 16 || number(head, 6, 2) != ROWS || places.size() < count * 4 ||
        image.size() < count * ROWS * 2 || number(places, 0, 2) != ' ')
        return false;
    for (size_t i = 0; i < count; i++) {
        uint16_t columns[8] = {};
        for (int y = 0; y < ROWS; y++) {
            uint32_t row = number(image, (i * ROWS + y) * 2, 2);
            for (int x = 0; x < 8; x++)
                if (row >> (7 - x) & 1) columns[x] |= 1 << y;
        }
        add(TEXT, uint8_t(number(places, i * 4, 2)), number(places, i * 4 + 2, 2), columns, 8);
    }
    add_figures(rom, "fontC", "_eng", DATE);
    add_figures(rom, "fontD", "", TIME);
    add_keys(rom);
    add_labels(rom);
    /* What is between the clock's figures: two pictures. */
    uint16_t slash[8] = {}, colon[2];
    for (int y = 0; y < 13; y++)
        for (int x = 0; x < 2 + (y & 1); x++) slash[6 - (y + 1) / 2 + x] |= 1 << (BASELINE - 11 + y);
    std::fill(colon, colon + 2, 0b1100011 << (BASELINE - 7));
    add(DATE, '/', 8, slash, 8);
    /* The game has the slash in all languages, but a German date has a dot there. It is never found, only drawn. */
    german_dot = uint16_t(glyphs.size());
    glyphs.push_back(glyphs.back());
    glyphs.back().code = '.';
    add(TIME, ':', 2, colon, 2);
    add_money(rom);
    for (int i = 0; i < int(std::size(LANGUAGES)); i++) add_days(rom, i);
    add_pages(rom);
    for (int i = 0; i < int(std::size(SIGNS)); i++) add(TEXT, uint16_t(SIGN + i), SIGN_WIDTH, SIGNS[i], SIGN_WIDTH);
    for (auto &list : by_start)
        std::stable_sort(list.begin(), list.end(),
                         [](uint16_t a, uint16_t b) { return glyphs[a].columns > glyphs[b].columns; });
    return true;
}

void find(const uint8_t *pixels, int width, int height, std::vector<melonDS::GLRenderer::sLetter> &out) {
    static std::vector<Hit> hits;
    hits.clear();
    for (int y = 0; y < height; y++) {
        const uint8_t *row = pixels + y * width;
        for (int x = 0; x < width; x++) {
            uint8_t color = row[x];
            /* The first pixel of a letter's first column. */
            if (!color || (y && row[x - width] == color)) continue;
            /* At the ends of what is selected, a letter has the color of the paper beside it. */
            if (x && row[x - 1] == color) {
                if (y < 3 || y + 6 >= height) continue;
                bool paper = true;
                for (int i = -3; paper && i <= 6; i++) paper = row[x - 1 + i * width] == color;
                if (!paper) continue;
            }
            int start = 1;
            while (start < ROWS && y + start < height && row[x + start * width] == color) start++;
            const auto &list = by_start[start];
            if (list.empty()) continue;
            /* The columns from the one before it on, each when it is needed first: ROWS rows above and below. */
            uint32_t columns[COLUMNS + 2];
            int known = 0;
            auto column = [&](int at) {
                for (; known <= at; known++) {
                    uint32_t bits = 0;
                    const int from = x - 1 + known;
                    if (from >= 0 && from < width)
                        for (int i = std::max(0, ROWS - y); i < 2 * ROWS && y - ROWS + i < height; i++)
                            bits |= uint32_t(pixels[(y - ROWS + i) * width + from] == color) << i;
                    columns[known] = bits;
                }
                return columns[at];
            };
            const size_t first = hits.size();
            for (uint16_t i : list) {
                const Glyph &g = glyphs[i];
                const int above = __builtin_ctz(g.bits[0]), shift = ROWS - above;
                auto is = [&](int at, uint16_t bits) { return uint16_t(column(at) >> shift) == bits; };
                constexpr uint16_t PAPER = 0xFFFF;
                if (!is(1, g.bits[0]) || !(is(0, 0) || is(0, PAPER))) continue;
                bool same = is(g.columns + 1, 0) || is(g.columns + 1, PAPER);
                for (int c = 1; same && c < g.columns; c++) same = is(c + 1, g.bits[c]);
                if (!same) continue;
                /* Some look alike and are only at different heights: their line tells which one it is. */
                bool twice = false;
                for (size_t h = first; h < hits.size(); h++)
                    twice |= hits[h].y == y - above && glyphs[hits[h].glyph].style == g.style;
                if (!twice) hits.push_back({x - g.first, y - above, color, i});
            }
        }
    }
    static std::vector<Hit> keys, figures, labels;
    keys.clear();
    labels.clear();
    figures.clear();
    auto style = [](const Hit &h) { return glyphs[h.glyph].style; };
    for (const Hit &h : hits)
        if (style(h) != TEXT) (style(h) == KEY ? keys : style(h) == LABEL ? labels : figures).push_back(h);
    std::erase_if(hits, [&](const Hit &h) { return style(h) != TEXT; });
    if (keys.size() >= KEYS) {
        /* A comma looks like an apostrophe: the other keys of the row have the same height. */
        const std::vector<Hit> all = keys;
        auto row = [&](const Hit &h) {
            return std::count_if(all.begin(), all.end(), [&](const Hit &o) { return o.y == h.y; });
        };
        std::erase_if(keys, [&](const Hit &h) {
            return std::any_of(all.begin(), all.end(), [&](const Hit &o) {
                return o.x == h.x && o.y != h.y && std::abs(o.y - h.y) < ROWS && row(o) > row(h);
            });
        });
        /* What is not in a row of them, nor of their color, only looks like one. */
        size_t colors[256] = {};
        for (const Hit &h : all) colors[h.color]++;
        const uint8_t usual = uint8_t(std::max_element(colors, colors + 256) - colors);
        std::erase_if(keys, [&](const Hit &h) {
            return h.color != usual && std::count_if(all.begin(), all.end(), [&](const Hit &o) { return o.y == h.y && o.color == usual; }) < 4;
        });
        /* Some look like letters of the font. */
        std::erase_if(hits, [&](const Hit &h) {
            return std::any_of(keys.begin(), keys.end(), [&](const Hit &k) {
                return std::abs(k.x - h.x) < 8 && std::abs(k.y - h.y) < 8;
            });
        });
        figures.clear();
    } else keys.clear();
    /* Only whole words. */
    std::sort(labels.begin(), labels.end(), [](const Hit &a, const Hit &b) {
        return a.color != b.color ? a.color < b.color : a.y != b.y ? a.y < b.y : a.x < b.x;
    });
    size_t kept = 0;
    for (size_t from = 0, to; from < labels.size(); from = to) {
        const auto next = [&](const Hit &a, const Hit &b) {
            const int gap = b.x - a.x - glyphs[a.glyph].width;
            return a.color == b.color && a.y == b.y && gap >= 0 && gap <= 2;
        };
        for (to = from + 1; to < labels.size() && next(labels[to - 1], labels[to]); to++) {}
        /* A number after a word is one, too. */
        const Hit *word = kept ? &labels[kept - 1] : nullptr;
        const bool number = word && word->y == labels[from].y && word->color == labels[from].color &&
                            labels[from].x > word->x && labels[from].x - word->x < 16 &&
                            std::all_of(labels.begin() + from, labels.begin() + to, [](const Hit &h) { return is_digit(glyphs[h.glyph].code); });
        if (!number && (to - from < 3 || !is_text(&labels[from], to - from))) continue;
        /* Some look like letters of the text, as a w: with no other ones it is text. */
        const bool plain = std::all_of(labels.begin() + from, labels.begin() + to, [&](const Hit &l) {
            const Glyph &a = glyphs[l.glyph];
            return std::any_of(hits.begin(), hits.end(), [&](const Hit &h) {
                const Glyph &b = glyphs[h.glyph];
                return h.color == l.color && h.x + b.first == l.x + a.first && b.columns == a.columns && b.ink == a.ink && std::abs(h.y - l.y) < ROWS;
            });
        });
        if (!number && plain) continue;
        std::copy(labels.begin() + from, labels.begin() + to, labels.begin() + kept);
        kept += to - from;
    }
    labels.resize(kept);
    std::erase_if(hits, [&](const Hit &h) {
        return std::any_of(labels.begin(), labels.end(), [&](const Hit &l) {
            return l.color == h.color && std::abs(l.x - h.x) < 5 && std::abs(l.y - h.y) < ROWS;
        });
    });
    const std::vector<Hit> all_figures = figures;
    std::erase_if(figures, [&](const Hit &h) {
        if (style(h) == MONEY || style(h) == DAY || style(h) == PAGE) return false;
        if (style(h) == DATE && glyphs[h.glyph].code == '/')
            return std::none_of(all_figures.begin(), all_figures.end(), [&](const Hit &o) {
                return style(o) == DATE && glyphs[o.glyph].code != '/' && o.color == h.color && std::abs(o.y - h.y) < 4 && std::abs(o.x - h.x) < 24;
            });
        if (style(h) == DATE) return glyphs[h.glyph].ink < 20;
        size_t count = 0;
        int left = h.x, right = h.x, ink = 0, there = 0;
        for (const Hit &o : all_figures)
            if (style(o) == TIME && o.y == h.y && o.color == h.color) {
                count++;
                left = std::min(left, o.x);
                right = std::max(right, o.x);
                ink += glyphs[o.glyph].ink;
            }
        if (count >= FIGURES) return false;
        /* A small amount of money: nothing else is beside it. */
        for (int y = std::max(h.y, 0); y < std::min(h.y + ROWS, height); y++)
            for (int x = std::max(left - 6, 0); x < std::min(right + 14, width); x++) there += pixels[y * width + x] == h.color;
        return there != ink;
    });

    std::sort(hits.begin(), hits.end(), [](const Hit &a, const Hit &b) {
        return a.color != b.color ? a.color < b.color : a.y != b.y ? a.y < b.y : a.x < b.x;
    });
    /* What is between the figures of a date. */
    auto slashes = [&](const Hit &h) {
        if (glyphs[h.glyph].code != '/') return false;
        int beside = 0;
        for (const Hit &f : figures)
            if (f.color == h.color && std::abs(f.y - h.y) < 4 && std::abs(f.x - h.x) <= 9) beside |= f.x < h.x ? 1 : 2;
        return beside == 3;
    };
    for (const Hit &h : hits)
        if (slashes(h)) figures.push_back(h);
    /* In an amount of money a zero looks like the letter, too, and the dot is that of the text. */
    /* Zeros alone are the o's of a sentence. */
    std::vector<bool> is_amount(figures.size());
    for (size_t i = 0; i < figures.size(); i++) is_amount[i] = style(figures[i]) == TIME && glyphs[figures[i].glyph].code != '0';
    for (bool more = true; more;) {
        more = false;
        for (size_t i = 0; i < figures.size(); i++)
            for (size_t k = 0; k < figures.size() && !is_amount[i]; k++) {
                const Hit &a = figures[i], &b = figures[k];
                if (is_amount[k] && style(a) == TIME && a.color == b.color && std::abs(a.y - b.y) < 6 && std::abs(a.x - b.x) < 14) is_amount[i] = more = true;
            }
    }
    auto amount = [&](const Hit &h, bool dot) {
        const float middle = h.x + glyphs[h.glyph].first + glyphs[h.glyph].columns / 2.f;
        int beside = 0;
        for (size_t i = 0; i < is_amount.size(); i++) {
            const Hit &f = figures[i];
            if (!is_amount[i] || f.color != h.color || std::abs(f.y - h.y) >= 6) continue;
            const float there = f.x + glyphs[f.glyph].first + glyphs[f.glyph].columns / 2.f;
            if (!dot && std::abs(there - middle) < 3) return true;
            if (std::abs(there - middle) < 10) beside |= there < middle ? 1 : 2;
        }
        return dot && beside == 3;
    };
    std::vector<Hit> dots;
    for (const Hit &h : hits)
        if (glyphs[h.glyph].code == '.' && style(h) == TEXT && amount(h, true)) dots.push_back(h);
    std::erase_if(hits, [&](const Hit &h) { return style(h) == TEXT && (amount(h, false) || (glyphs[h.glyph].code == '.' && amount(h, true))); });
    figures.insert(figures.end(), dots.begin(), dots.end());
    static std::vector<Hit> text, others;
    text.clear();
    others.clear();
    struct Run {
        size_t from, count, odd;
    };
    static std::vector<Run> written;
    written.clear();
    auto end = [&](const Hit &h) { return h.x + glyphs[h.glyph].width; };
    for (size_t from = 0, to; from < hits.size(); from = to) {
        for (to = from + 1; to < hits.size() && hits[to].color == hits[from].color && hits[to].y == hits[from].y &&
                            hits[to].x - end(hits[to - 1]) <= LONGEST_GAP; to++) {}
        int left, right;
        const bool selected = std::all_of(hits.begin() + from, hits.begin() + to, [&](const Hit &h) { return is_selected(h, pixels, width, height, left, right); });
        if (selected || is_text(&hits[from], to - from)) text.insert(text.end(), hits.begin() + from, hits.begin() + to);
        else if (is_written(&hits[from], to - from, pixels, width, height))
            written.push_back({from, to - from, size_t(std::count_if(hits.begin() + from, hits.begin() + to, [](const Hit &h) { return glyphs[h.glyph].code >= 0x7F && glyphs[h.glyph].code < SIGN; }))});
        else others.insert(others.end(), hits.begin() + from, hits.begin() + to);
    }
    /* Signs alone can be read at more than one height: the usual ones it is. */
    std::sort(written.begin(), written.end(), [](const Run &a, const Run &b) { return a.count != b.count ? a.count > b.count : a.odd < b.odd; });
    for (const Run &run : written) {
        const auto begin = hits.begin() + run.from, stop = begin + run.count;
        const bool known = std::any_of(begin, stop, [&](const Hit &h) {
            return std::any_of(text.begin(), text.end(), [&](const Hit &t) {
                return t.color == h.color && std::abs(t.x - h.x) < 4 && std::abs(t.y - h.y) < ROWS / 2;
            });
        });
        if (!known) text.insert(text.end(), begin, stop);
    }
    /* The full stop after a word in another color. */
    const size_t sure = text.size();
    for (const Hit &h : others)
        for (size_t i = 0; i < sure; i++)
            if (text[i].y == h.y && text[i].color != h.color && h.x - end(text[i]) >= 0 && h.x - end(text[i]) <= 2) {
                text.push_back(h);
                break;
            }
    /* The clock's zero looks like an o: words with several of them are no clock. */
    std::erase_if(figures, [&](const Hit &h) {
        return std::any_of(text.begin(), text.end(), [&](const Hit &t) {
            return t.color == h.color && std::abs(t.x - h.x) <= 2 && std::abs(t.y - h.y) < ROWS / 2;
        });
    });
    std::sort(text.begin(), text.end(), [](const Hit &a, const Hit &b) { return a.y != b.y ? a.y < b.y : a.x < b.x; });

    float pen = 0;
    const size_t first_out = out.size();
    for (size_t i = 0; i < text.size(); i++) {
        const Hit &h = text[i];
        const Hit *before = i && text[i - 1].y == h.y ? &text[i - 1] : nullptr;
        const Hit *after = i + 1 < text.size() && text[i + 1].y == h.y ? &text[i + 1] : nullptr;
        const int gap = before ? h.x - end(*before) : LONGEST_GAP + 1;
        uint16_t glyph = h.glyph, code = glyphs[glyph].code;
        if (code == '0' || code == 'O') {
            /* The game draws both alike: what is beside it tells. */
            uint16_t left = gap <= 2 ? glyphs[before->glyph].code : 0;
            uint16_t right = after && after->x - end(h) <= 2 ? glyphs[after->glyph].code : 0;
            bool letter = (is_letter(left) && left != 'O') || (is_letter(right) && right != 'O');
            glyph = uint16_t((letter ? 'O' : '0') - ' ');
        }
        const Glyph &g = glyphs[glyph];
        float shift = 0;
        if (glyph < drawn.size()) {
            /* Only what is before a letter counts: none moves while the game writes the rest. */
            const Shape &s = drawn[glyph];
            if (gap <= 2) {
                float place = h.x + g.first + g.columns / 2.f - (s.left + s.right) / 2;
                /* Thin ones would touch. */
                pen += std::clamp((place - pen) * PULL, g.columns < 3 ? CLOSER / 4 : CLOSER, WIDER);
            } else {
                float off = gap <= LONGEST_GAP ? pen - end(*before) - 1 : 0;
                const float written = gap <= LONGEST_GAP ? pen + 3 : 0; /* wide ones before it take more than their place */
                pen = std::max(h.x + g.first - s.left + off * REST, written);
            }
            shift = pen - h.x;
            pen += s.advance;
        }
        out.push_back({int16_t(h.x), int16_t(h.y), glyph, h.color, g.width, g.first, g.columns, shift});
    }
    /* What is selected has a box, which is drawn with its first letter: see typing.cpp. */
    std::pair<int, int> last{};
    for (size_t i = 0; i < text.size(); i++) {
        std::pair<int, int> box;
        auto &l = out[first_out + i];
        if (!is_selected(text[i], pixels, width, height, box.first, box.second) || (box == last && i && text[i - 1].y == text[i].y)) continue;
        l.Box[0] = int16_t(box.first - l.X);
        l.Box[1] = int16_t(box.second - l.X);
        last = box;
    }
    /* Each word is where the game has it, in the middle. */
    for (size_t from = 0, to; from < labels.size(); from = to) {
        float wide = 0;
        for (to = from; to < labels.size() && labels[to].y == labels[from].y && labels[to].color == labels[from].color &&
                        (to == from || labels[to].x - end(labels[to - 1]) <= 2); to++)
            if (labels[to].glyph < drawn.size()) wide += drawn[labels[to].glyph].advance;
        float at = (labels[from].x + end(labels[to - 1]) - wide) / 2;
        for (size_t i = from; i < to; i++) {
            const Hit &h = labels[i];
            const Glyph &g = glyphs[h.glyph];
            out.push_back({int16_t(h.x), int16_t(h.y), h.glyph, h.color, g.width, g.first, g.columns, at - h.x});
            if (h.glyph < drawn.size()) at += drawn[h.glyph].advance;
        }
    }
    /* Each of these is where the game has it, in the middle. */
    const bool german = std::any_of(figures.begin(), figures.end(), [&](const Hit &h) { return style(h) == DAY && glyphs[h.glyph].code / 8 == GERMAN; });
    for (const auto *list : {&keys, &figures})
        for (const Hit &h : *list) {
            const Glyph &g = glyphs[h.glyph];
            float shift = 0;
            if (german && style(h) == DATE && g.code == '/' && german_dot < drawn.size()) {
                /* where the slash has its foot */
                shift = 1.5f - (drawn[german_dot].left + drawn[german_dot].right) / 2;
                out.push_back({int16_t(h.x), int16_t(h.y), german_dot, h.color, g.width, g.first, g.columns, shift});
                continue;
            }
            if (h.glyph < drawn.size())
                shift = g.first + g.columns / 2.f - (drawn[h.glyph].left + drawn[h.glyph].right) / 2;
            out.push_back({int16_t(h.x), int16_t(h.y), h.glyph, h.color, g.width, g.first, g.columns, shift});
        }
}
}
