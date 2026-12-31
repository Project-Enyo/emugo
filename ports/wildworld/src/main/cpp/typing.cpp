#include "typing.h"

#include <algorithm>
#include <cmath>

#include "letters.h"

namespace {
using screens::Letter;
using Shape = melonDS::GLRenderer::sShownShape;

/* All letters are a little narrower than in other texts, so that a line gets hardly longer than the game's. */
constexpr float NARROW = 0.92f;
constexpr size_t KEYS = 20;
/* Where a line has to end, as all of the game's papers do. */
constexpr float LAST = 236;
constexpr int ROWS = letters::ROWS, NEAR = 4; /* so far above and below it a finger still means a line */

struct Line {
    int y;
    /* Columns of the game, and where they are seen. */
    std::vector<std::pair<float, float>> places;
};
std::vector<Line> lines;

float along(const std::vector<std::pair<float, float>> &places, float x, bool back) {
    const auto from = [&](const auto &p) { return back ? p.second : p.first; };
    const auto to = [&](const auto &p) { return back ? p.first : p.second; };
    if (x <= from(places.front())) return x - from(places.front()) + to(places.front());
    for (size_t i = 1; i < places.size(); i++) {
        const float a = from(places[i - 1]), b = from(places[i]);
        if (x < b) return to(places[i - 1]) + (to(places[i]) - to(places[i - 1])) * (x - a) / (b - a);
    }
    return x - from(places.back()) + to(places.back());
}

/* It blinks between two letters: a sprite of 8 by 16 with the usual edge around it, and its bar begins at the left. */
constexpr float EDGE = 2, BAR = 2;
bool is_cursor(const Shape &s, const Letter &l) {
    return s.Lower && s.Kind == melonDS::GLRenderer::PICTURE && s.Place[2] == 8 + EDGE * 2 && s.Place[5] == 16 + EDGE * 2 && s.Order < l.order &&
           fabsf(s.Place[1] + EDGE - l.y) < 4;
}

void set_line(screens::Text &text, Letter **begin, Letter **end) {
    const auto &font = letters::font();
    const auto &shapes = letters::shapes();
    Letter **last = end - 1;
    const auto after = [&](const Letter &l) { return float(l.x + font[l.glyph].width + 1); };
    const float space = shapes[0].advance / float(font[0].width + 1);
    Line line{(*begin)->y, {}};
    /* How long it is as it is, to have it end on the paper. */
    float length = 0;
    for (Letter **l = begin; l != end; l++) {
        length += shapes[(*l)->glyph].advance;
        if (l != begin) length += std::max((*l)->x - after(**(l - 1)), 0.f) * space;
    }
    const float start = float((*begin)->x + font[(*begin)->glyph].first);
    const float narrow = std::min(NARROW, std::max(LAST - start, after(**last) - start) / length);
    float pen = start - shapes[(*begin)->glyph].left * narrow;
    for (Letter **at = begin; at != end; at++) {
        Letter &l = **at;
        if (at != begin) pen += std::max(l.x - after(**(at - 1)), 0.f) * space * narrow;
        l.shift = pen - l.x;
        l.narrow = narrow;
        line.places.emplace_back(float(l.x), pen);
        pen += shapes[l.glyph].advance * narrow;
        line.places.emplace_back(after(l), pen);
    }

    /* The cursor goes where it is in this text. */
    int hidden[2] = {0, 0};
    for (size_t i = 0; i < text.shapes.size(); i++) {
        const Shape &s = text.shapes[i];
        if (!is_cursor(s, **begin)) continue;
        const float middle = s.Place[0] + EDGE + BAR / 2;
        if (middle < (*begin)->x - 4 || middle > after(**last) + 40) continue;
        hidden[0] = int(middle) - 2, hidden[1] = int(middle) + 3;
        if (text.moves.size() < text.shapes.size()) text.moves.resize(text.shapes.size());
        /* It is between two letters. */
        float place = middle;
        for (const auto &p : line.places)
            if (fabsf(p.first - middle) < 3 && (place == middle || fabsf(p.first - middle) < fabsf(place - middle))) place = p.first;
        text.moves[i].first = along(line.places, place, false) - middle;
    }

    /* The box of what is selected goes along. */
    std::vector<std::pair<int, int>> boxes;
    for (Letter **at = begin; at != end; at++) {
        Letter &l = **at;
        if (l.box[1] <= l.box[0]) continue;
        const std::pair<int, int> box{l.x + l.box[0], l.x + l.box[1]};
        boxes.push_back(box);
        l.box_at[0] = along(line.places, float(box.first), false);
        l.box_at[1] = along(line.places, float(box.second), false);
    }
    const auto box_of = [&](const Letter &l) {
        const int middle = l.x + font[l.glyph].first + font[l.glyph].columns / 2;
        for (size_t i = 0; i < boxes.size(); i++)
            if (middle >= boxes[i].first && middle < boxes[i].second) return int(i);
        return -1;
    };
    /* A letter gets its color where neither the cursor nor the edge of a box is close, if need be from another one. */
    const auto best = [&](const Letter &l) {
        const auto &g = font[l.glyph];
        std::pair<int, int> out{-1, l.x + g.first};
        for (int x = l.x + g.first; x < l.x + g.first + g.columns; x++) {
            int far = ROWS;
            if (hidden[1] > hidden[0]) far = std::min(far, std::max({hidden[0] - 1 - x, x - hidden[1], 0}));
            for (const auto &box : boxes) far = std::min({far, abs(x - box.first), abs(x - box.second)});
            out = std::max(out, {far, x});
        }
        return out;
    };
    constexpr int ENOUGH = 3;
    for (Letter **at = begin; at != end; at++) {
        auto color = best(**at);
        for (Letter **other = begin; color.first < ENOUGH && other != end; other++)
            if (box_of(**other) == box_of(**at)) color = std::max(color, best(**other));
        (*at)->from = color.second;
    }
    /* What else is in front of it hides it. */
    const float left = line.places.front().second, right = line.places.back().second;
    for (const Shape &s : text.shapes)
        if (s.Lower && s.Order < (*begin)->order && !is_cursor(s, **begin) && s.Clip[0] < right && s.Clip[2] > left &&
            s.Clip[1] < line.y + ROWS && s.Clip[3] > line.y)
            for (Letter **at = begin; at != end; at++) (*at)->covered = true;
    lines.push_back(std::move(line));
}
}

bool typing::lay_out(screens::Text &text) {
    lines.clear();
    const auto &font = letters::font();
    const auto &shapes = letters::shapes();
    size_t keys = 0;
    int top = screens::HEIGHT;
    static std::vector<Letter *> all;
    all.clear();
    for (Letter &l : text.letters) {
        if (!l.lower) continue;
        const auto style = font[l.glyph].style;
        if (style == letters::KEY) {
            keys++;
            top = std::min(top, l.y);
        } else if (style == letters::TEXT && size_t(l.glyph) < shapes.size()) all.push_back(&l);
    }
    if (keys < KEYS) return false;
    std::erase_if(all, [&](const Letter *l) { return l->y >= top - 8; });
    std::sort(all.begin(), all.end(), [](const Letter *a, const Letter *b) {
        return a->layer != b->layer ? a->layer < b->layer : a->y != b->y ? a->y < b->y : a->x < b->x;
    });
    for (size_t from = 0, to; from < all.size(); from = to) {
        for (to = from + 1; to < all.size() && all[to]->y == all[from]->y && all[to]->layer == all[from]->layer; to++) {}
        set_line(text, all.data() + from, all.data() + to);
    }
    return true;
}

float typing::column(float x, float y) {
    for (const Line &line : lines)
        if (y >= line.y - NEAR && y < line.y + ROWS + NEAR) return along(line.places, x, true);
    return x;
}
