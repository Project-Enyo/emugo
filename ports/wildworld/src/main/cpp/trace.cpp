#include "trace.h"

#include <math.h>

#include <algorithm>
#include <atomic>
#include <optional>
#include <thread>

namespace trace {
namespace {
struct Point {
    float x, y;
};
Point operator+(Point a, Point b) { return {a.x + b.x, a.y + b.y}; }
Point operator-(Point a, Point b) { return {a.x - b.x, a.y - b.y}; }
Point operator*(Point a, float b) { return {a.x * b, a.y * b}; }
float length(Point a) { return hypotf(a.x, a.y); }

int part(uint32_t color, int i) { return color >> (i * 8) & 255; }

int distance(uint32_t a, uint32_t b) {
    int out = 0;
    for (int i = 0; i < 4; i++) out += abs(part(a, i) - part(b, i));
    return out;
}

int apart(uint32_t a, uint32_t b) { return distance(a & 0xFFFFFF, b & 0xFFFFFF); }

/* How far c is on the way from a to b, or -1 if it is not between them. */
float between(uint32_t a, uint32_t b, uint32_t c) {
    if (!(a >> 24) || !(b >> 24) || !(c >> 24)) return -1;
    float way = 0, along = 0, off = 0;
    for (int i = 0; i < 3; i++) {
        const float d = part(b, i) - part(a, i), e = part(c, i) - part(a, i);
        way += d * d;
        along += d * e;
    }
    if (way < 900) return -1;
    along /= way;
    if (along < 0.12f || along > 0.88f) return -1;
    for (int i = 0; i < 3; i++) {
        const float e = part(a, i) + along * (part(b, i) - part(a, i)) - part(c, i);
        off += e * e;
    }
    return off < 0.006f * way + 260 ? along : -1;
}

struct Image {
    std::vector<uint32_t> pixels;
    int width, height;

    uint32_t at(int x, int y) const { return pixels[y * width + x]; }
};

/* Two colors in turn, for one between them. */
void mix_dither(Image &image) {
    Image from = image;
    std::vector<uint8_t> mixed(from.pixels.size());
    for (int y = 1; y + 1 < image.height; y++) {
        for (int x = 1; x + 1 < image.width; x++) {
            const uint32_t own = from.at(x, y), other = from.at(x + 1, y);
            if (own == other || (own ^ other) >> 24 || distance(own, other) > 260) continue;
            if (from.at(x - 1, y) != other || from.at(x, y - 1) != other || from.at(x, y + 1) != other) continue;
            int same = 0;
            for (int i = 0; i < 4; i++) same += from.at(x + (i & 1) * 2 - 1, y + (i >> 1) * 2 - 1) == own;
            if (same < 3) continue;
            const uint32_t half = ((own ^ other) & 0xFEFEFEFE) / 2 + (own & other);
            for (int i = 0; i < 5; i++) {
                constexpr int XS[] = {0, 1, -1, 0, 0}, YS[] = {0, 0, 0, 1, -1};
                image.pixels[(y + YS[i]) * image.width + x + XS[i]] = half;
            }
        }
    }
}

/* What was put between two colors to make a slope look smoother goes to the nearer one, from up to two pixels away as
 * there may be two of them in a row. Long lines of such a color are meant, unless they hardly differ. */
void sharpen(Image &image) {
    constexpr int LONG = 24;
    const Image from = image;
    const int w = image.width, h = image.height;
    auto inside = [&](int x, int y) { return x >= 0 && y >= 0 && x < w && y < h; };
    std::vector<uint8_t> solid(w * h);
    for (int y = 0; y + 1 < h; y++) {
        for (int x = 0; x + 1 < w; x++) {
            const uint32_t *p = &from.pixels[y * w + x];
            const auto same = [&](uint32_t q) { return q == *p || (q >> 24 < 255 && *p >> 24 < 255); };
            if (same(p[1]) && same(p[w]) && same(p[w + 1])) solid[y * w + x] = solid[y * w + x + 1] = solid[(y + 1) * w + x] = solid[(y + 1) * w + x + 1] = 1;
        }
    }
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            const uint32_t own = from.pixels[y * w + x];
            if (solid[y * w + x] || own >> 24 < 255) continue;
            constexpr int DX[] = {1, 0, 1, 1}, DY[] = {0, 1, 1, -1};
            int most = 0;
            uint32_t to = own;
            float side = 0.5f;
            uint32_t ends[2] = {};
            for (int way = 0; way < 4; way++) {
                for (int i = 0; i < 4; i++) {
                    const int m = (i & 1) + 1, n = (i >> 1) + 1;
                    const int x0 = x - DX[way] * m, y0 = y - DY[way] * m, x1 = x + DX[way] * n, y1 = y + DY[way] * n;
                    if (!inside(x0, y0) || !inside(x1, y1)) continue;
                    const uint32_t a = from.pixels[y0 * w + x0], b = from.pixels[y1 * w + x1];
                    if (a == own || b == own || a == b) continue;
                    const int way_ = apart(a, b);
                    if (way_ <= most) continue;
                    const float t = between(a, b, own);
                    if (t < 0) continue;
                    /* A thin line would fall to pieces. */
                    const bool thin0 = !solid[y0 * w + x0], thin1 = !solid[y1 * w + x1];
                    most = way_;
                    side = t;
                    ends[0] = a;
                    ends[1] = b;
                    to = t < (thin0 == thin1 ? 0.5f : thin0 ? 0.62f : 0.38f) ? a : b;
                }
            }
            if (!most) continue;
            if (side > 0.25f && side < 0.75f) {
                /* True if there is a long one that does not go over into them bit by bit. */
                auto meant = [&](int dx, int dy) {
                    int n = 1, bits = 0, sides[2] = {};
                    for (int s = 0; s < 2; s++) {
                        int k = s ? 1 : -1;
                        for (; inside(x + dx * k, y + dy * k) && from.pixels[(y + dy * k) * w + x + dx * k] == own; k += s ? 1 : -1) n++;
                        if (!inside(x + dx * k, y + dy * k)) continue;
                        const uint32_t beyond = from.pixels[(y + dy * k) * w + x + dx * k];
                        sides[s] = beyond == ends[0] ? 1 : beyond == ends[1] ? 2 : 0;
                        bits += between(ends[0], ends[1], beyond) >= 0;
                    }
                    return n >= LONG && bits < 2 && !(bits && (sides[0] || sides[1])) && !(sides[0] && sides[1] && sides[0] != sides[1]);
                };
                if (meant(1, 0) || meant(0, 1)) continue;
            }
            image.pixels[y * w + x] = to;
        }
    }
}

/* What is left of such colors, where three of them met: specks and dashes that are nearly between what is around them. */
void sweep(Image &image) {
    constexpr size_t MOST = 12, MOST_IN_ROW = 48;
    const int w = image.width, h = image.height;
    std::vector<int> all, open;
    for (int round = 0; round < 3; round++) {
        std::vector<uint8_t> seen(w * h);
        bool changed = false;
        for (int start = 0; start < w * h; start++) {
            const uint32_t own = image.pixels[start];
            if (seen[start] || own >> 24 < 255) continue;
            all.clear();
            open.assign(1, start);
            seen[start] = 1;
            bool solid = false;
            struct Next {
                uint32_t color;
                int count;
            };
            std::vector<Next> around;
            while (!open.empty()) {
                const int i = open.back(), x = i % w, y = i / w;
                open.pop_back();
                all.push_back(i);
                solid |= x + 1 < w && y + 1 < h && image.pixels[i + 1] == own && image.pixels[i + w] == own && image.pixels[i + w + 1] == own;
                for (int k = 0; k < 8; k++) {
                    constexpr int XS[] = {1, -1, 0, 0, 1, 1, -1, -1}, YS[] = {0, 0, 1, -1, 1, -1, 1, -1};
                    const int u = x + XS[k], v = y + YS[k];
                    if (u < 0 || v < 0 || u >= w || v >= h) continue;
                    const int n = v * w + u;
                    const uint32_t c = image.pixels[n];
                    if (c == own) {
                        if (!seen[n]) seen[n] = 1, open.push_back(n);
                    } else if (k < 4) {
                        auto it = std::find_if(around.begin(), around.end(), [&](const Next &o) { return o.color == c; });
                        if (it == around.end()) around.push_back({c, 1});
                        else it->count++;
                    }
                }
            }
            if (solid || all.size() > MOST_IN_ROW) continue;
            if (all.size() > MOST) {
                /* A dash along a border has another color on each side, a line that is meant the same. */
                const int first = *std::min_element(all.begin(), all.end()), last = *std::max_element(all.begin(), all.end());
                const bool row = last - first == int(all.size()) - 1, column = last - first == (int(all.size()) - 1) * w;
                if (!row && !column) continue;
                const int middle = all[all.size() / 2], beside = row ? w : 1;
                if (middle < beside || middle + beside >= w * h || image.pixels[middle - beside] == image.pixels[middle + beside]) continue;
                /* The edge of what lies on nothing known. */
                if (!image.pixels[middle - beside] || !image.pixels[middle + beside]) continue;
            }
            /* In every color, it is no further out than what is around it, and not just as dark or as bright. */
            bool within = !around.empty();
            int apart_most = 0;
            for (int i = 0; i < 3; i++) {
                int low = 255, high = 0;
                for (const Next &o : around)
                    if (o.color >> 24) low = std::min(low, part(o.color, i)), high = std::max(high, part(o.color, i));
                within &= part(own, i) >= low - 12 && part(own, i) <= high + 12;
                apart_most = std::max(apart_most, high - low);
            }
            if (!within && all.size() <= 3 && around.size() > 1) {
                /* A gray, where a black border goes over into something colorful. */
                auto light = [](uint32_t c) { return part(c, 0) * 2 + part(c, 1) * 5 + part(c, 2); };
                int low = 255 * 8, high = 0;
                for (const Next &o : around)
                    if (o.color >> 24) low = std::min(low, light(o.color)), high = std::max(high, light(o.color));
                within = light(own) > low + (high - low) / 6 && light(own) < high;
            }
            if (!within || apart_most < 24) continue;
            uint32_t to = own;
            float best = 1e9f;
            for (const Next &o : around) {
                if (o.color >> 24 < 255) continue;
                const float far = apart(o.color, own) / (1 + 3.f * o.count / all.size());
                if (far < best) best = far, to = o.color;
            }
            for (int i : all) image.pixels[i] = to;
            changed |= to != own;
        }
        if (!changed) break;
    }
}

/* The map of the town: grass, sand, snow and water are drawn with coarse stairs, which all stand for something round. */
struct Land {
    std::vector<uint32_t> colors;
    bool has(uint32_t c) const { return std::find(colors.begin(), colors.end(), c) != colors.end(); }
};

Land find_land(Image &image) {
    constexpr uint32_t FRAME = 0xFF48A0A0, WATER = 0xFFF8B800;
    Land land;
    if (image.width < 256 || image.height < 192) return land;
    int x0 = image.width, y0 = image.height, x1 = 0, y1 = 0, frame = 0, water = 0;
    for (int y = 0; y < image.height; y++)
        for (int x = 0; x < image.width; x++) {
            const uint32_t c = image.at(x, y);
            water += c == WATER;
            if (c != FRAME) continue;
            frame++;
            x0 = std::min(x0, x), x1 = std::max(x1, x), y0 = std::min(y0, y), y1 = std::max(y1, y);
        }
    if (frame < 150 || water < 300 || x1 - x0 < 100 || y1 - y0 < 100) return land;
    /* The frame is open at the bottom, where the sea is. */
    y1 = std::min(y1 + 12, image.height - 1);
    std::vector<std::pair<uint32_t, int>> counts;
    for (int y = y0 + 2; y <= y1; y++)
        for (int x = x0 + 2; x < x1 - 1; x++) {
            const uint32_t c = image.at(x, y);
            auto it = std::find_if(counts.begin(), counts.end(), [&](auto &one) { return one.first == c; });
            if (it == counts.end()) counts.push_back({c, 1});
            else it->second++;
        }
    for (auto [c, count] : counts)
        if (count >= 350 && c >> 24 == 255) land.colors.push_back(c);
    /* The pixels where one goes over into another one belong to what they have more of beside them. */
    for (int round = 0; round < 3; round++) {
        const Image from = image;
        for (int y = y0 + 2; y <= y1; y++)
            for (int x = x0 + 2; x < x1 - 1; x++) {
                const uint32_t own = from.at(x, y);
                if (land.has(own)) continue;
                int most = 0;
                uint32_t to = own;
                for (uint32_t c : land.colors) {
                    int count = 0;
                    for (int v = -1; v <= 1; v++)
                        for (int u = -1; u <= 1; u++)
                            if (x + u >= 0 && y + v >= 0 && x + u < image.width && y + v < image.height && from.at(x + u, y + v) == c)
                                count += u && v ? 2 : 3;
                    if (count > most) most = count, to = c;
                }
                if (most >= 6) image.pixels[y * image.width + x] = to;
            }
    }
    return land;
}

/* The borders are paths along the pixels' sides. */
struct Path {
    std::vector<Point> points; /* in the middle of each side */
    std::vector<Point> corners; /* where they meet: one more than those, or as many if it is closed */
    std::vector<uint32_t> before, behind; /* the colors on the left and on the right of each side */
    bool closed = false;
    int start[2] = {-1, -1}, end[2] = {-1, -1};
    std::vector<Point> line;
    std::vector<float> where; /* for each point of the line: n at the corner n, n + 0.5 in the middle of its side */
};

/* The smoothest line, that is the least bent, no further than this from each point. */
constexpr float OFF = 0.5f;
constexpr int ROUNDS = 36;
constexpr float TIP = 0.08f;

/* Solves for two right sides a matrix with two lines beside the main one. */
void solve(std::vector<double> &d, std::vector<double> &e, std::vector<double> &f, std::vector<double> *r) {
    const int n = d.size();
    for (int i = 0; i < n; i++) {
        for (int k = 1; k <= 2 && i + k < n; k++) {
            const double m = (k == 1 ? e[i] : f[i]) / d[i];
            if (k == 1) {
                d[i + 1] -= m * e[i];
                if (i + 2 < n) e[i + 1] -= m * f[i];
            } else {
                d[i + 2] -= m * f[i];
            }
            for (int s = 0; s < 2; s++) r[s][i + k] -= m * r[s][i];
        }
    }
    for (int i = n - 1; i >= 0; i--)
        for (int s = 0; s < 2; s++)
            r[s][i] = (r[s][i] - (i + 1 < n ? e[i] * r[s][i + 1] : 0) - (i + 2 < n ? f[i] * r[s][i + 2] : 0)) / d[i];
}

/* How far each point may go: the middle of a long straight side stays. What is round has sides that get shorter bit by
 * bit, a straight one is much longer than those beside it. */
std::vector<float> freedom(const std::vector<Point> &p, const std::vector<Point> &ways) {
    const int n = p.size();
    std::vector<float> out(n, OFF);
    struct Run {
        int from, count;
        Point way;
    };
    std::vector<Run> runs;
    /* The end of what is one pixel thin, or a tip: it would get shorter. */
    auto tip = [&](int i) {
        if (i < 1 || i + 1 >= n) return false;
        const Point a = ways[i - 1], b = ways[i + 1], own = ways[i];
        return (a.x || a.y) && (own.x || own.y) && a.x == -b.x && a.y == -b.y;
    };
    for (int i = 1; i + 1 < n; i++)
        if (tip(i) && !(tip(i - 2) && tip(i + 2))) out[i] = TIP; /* several are teeth: two colors in turn */
    for (int i = 0; i < n; i++) {
        const Point way = ways[i];
        if (!way.x && !way.y) continue; /* an end */
        if (!runs.empty() && runs.back().from + runs.back().count == i && runs.back().way.x == way.x && runs.back().way.y == way.y)
            runs.back().count++;
        else
            runs.push_back({i, 1, way});
    }
    const int count = runs.size();
    for (int i = 0; i < count; i++) {
        /* The next one that goes the same way. */
        auto beside = [&](int step) {
            const int k = i + step * 2;
            if (k < 0 || k >= count || runs[i + step].count > 1) return 0;
            return runs[k].way.x == runs[i].way.x && runs[k].way.y == runs[i].way.y ? runs[k].count : 0;
        };
        const int before = beside(-1), behind = beside(1), own = runs[i].count;
        if (own < 4 || own < 4 * std::max(before, behind) + 2) continue;
        const int first = before * 2, last = own - behind * 2;
        for (int k = first; k < last; k++) out[runs[i].from + k] = 0.02f;
    }
    return out;
}

std::vector<Point> relax(const std::vector<Point> &given, const std::vector<Point> &ways, bool first_fixed, bool last_fixed) {
    const int n = given.size();
    if (n < 3) return given;
    /* How far apart they are on the line, not on the stairs. */
    std::vector<Point> rough = given;
    for (int round = 0; round < 3; round++) {
        std::vector<Point> next = rough;
        for (int i = 1; i + 1 < n; i++) next[i] = (rough[i - 1] + rough[i] * 2 + rough[i + 1]) * 0.25f;
        rough = next;
    }
    std::vector<double> gap(n - 1);
    for (int i = 0; i + 1 < n; i++) gap[i] = std::max(length(rough[i + 1] - rough[i]), 0.25f);
    std::vector<float> room = freedom(given, ways);
    if (first_fixed) room[0] = 0;
    if (last_fixed) room[n - 1] = 0;
    std::vector<double> d(n), e(n), f(n), weight(n, 1), r[2];
    for (auto &one : r) one.resize(n);
    constexpr double PULL = 0.05;
    constexpr float SHARP = 0.3f; /* what is bent more than that may just as well be a corner */
    std::vector<Point> in = given, rest(n, {0, 0});
    std::vector<float> stiff(n, 1);
    for (int i = 0; i < n; i++)
        if (room[i] == TIP)
            for (int k = std::max(i - 1, 0); k <= std::min(i + 1, n - 1); k++) stiff[k] = 0.1f;
    for (int round = 0; round < ROUNDS; round++) {
        std::fill(d.begin(), d.end(), PULL);
        std::fill(e.begin(), e.end(), 0);
        std::fill(f.begin(), f.end(), 0);
        for (int i = 1; i + 1 < n; i++) {
            const double g = gap[i - 1], h = gap[i], half = (g + h) / 2, a = 1 / (half * g), c = 1 / (half * h), b = -a - c;
            if (round && round % 6 == 0) {
                const float bent = length(in[i - 1] * a + in[i] * b + in[i + 1] * c);
                weight[i] = bent > SHARP ? SHARP / bent : 1;
            }
            const double s = half * weight[i] * stiff[i];
            d[i - 1] += s * a * a, d[i] += s * b * b, d[i + 1] += s * c * c;
            e[i - 1] += s * a * b, e[i] += s * b * c, f[i - 1] += s * a * c;
        }
        for (int i = 0; i < n; i++) {
            const double pull = room[i] == 0 ? 1e5 : room[i] < OFF ? 5 : PULL;
            d[i] += pull - PULL;
            const Point to = in[i] - rest[i];
            r[0][i] = pull * to.x;
            r[1][i] = pull * to.y;
        }
        solve(d, e, f, r);
        for (int i = 0; i < n; i++) {
            const Point there = Point{float(r[0][i]), float(r[1][i])} + rest[i];
            Point off = there - given[i];
            const float far = length(off);
            if (far > room[i]) off = off * (room[i] / far);
            in[i] = given[i] + off;
            rest[i] = room[i] == 0 ? Point{0, 0} : there - in[i];
        }
    }
    return in;
}

/* Where two straight sides meet, it stays a corner. */
bool is_corner(const Path &path, int i) {
    const int n = path.points.size(), LONG = 3;
    if (!path.closed && (i < LONG || i + LONG > n)) return false;
    if (n < LONG * 2) return false;
    auto way = [&](int side) {
        const int a = (side % n + n) % n;
        const Point p = path.corners[a], q = path.corners[(a + 1) % path.corners.size()];
        return q - p;
    };
    const Point in = way(i - 1), out = way(i);
    if (in.x * out.x + in.y * out.y != 0) return false;
    for (int k = 1; k <= LONG; k++) {
        const Point a = way(i - k) - in, b = way(i + k - 1) - out;
        if (a.x || a.y || b.x || b.y) return false;
    }
    return true;
}

/* A curve through these points, as a line of short pieces. */
void draw_curve(Path &path, const std::vector<Point> &p, const std::vector<float> &where, bool around) {
    constexpr int PIECES = 4; /* even: corners are halfway between two middles */
    const int n = p.size();
    auto at = [&](int k) { return around ? p[((k % (n - 1)) + n - 1) % (n - 1)] : p[std::clamp(k, 0, n - 1)]; };
    for (int i = 0; i + 1 < n; i++) {
        const Point p0 = at(i - 1), p1 = p[i], p2 = p[i + 1], p3 = at(i + 2);
        for (int k = 0; k < PIECES; k++) {
            const float t = float(k) / PIECES, u = t * t, v = u * t;
            path.line.push_back((p1 * 2 + (p2 - p0) * t + (p0 * 2 - p1 * 5 + p2 * 4 - p3) * u + (p1 * 3 - p0 - p2 * 3 + p3) * v) * 0.5f);
            path.where.push_back(where[i] + (where[i + 1] - where[i]) * t);
        }
    }
    path.line.push_back(p.back());
    path.where.push_back(where.back());
}

/* The straight line that the sides from here on make, as many as it can be. */
struct Leg {
    Point middle, way;
    float length = 0;
    Point first; /* the way that its first three sides go */
};

Leg find_leg(const Path &path, int from, int step) {
    constexpr int MOST = 10, LEAST = 4;
    constexpr float STRAIGHT = 0.25f;
    const int n = path.points.size();
    Leg best;
    std::vector<Point> list;
    list.reserve(MOST);
    for (int k = 0; k < MOST; k++) {
        const int at = from + k * step;
        if (path.closed ? k >= n / 2 : at < 0 || at >= n) break;
        list.push_back(path.points[(at % n + n) % n]);
        if (k + 1 < LEAST) continue;
        Point middle{0, 0};
        for (Point p : list) middle = middle + p;
        middle = middle * (1.f / list.size());
        float xx = 0, xy = 0, yy = 0;
        for (Point p : list) {
            const Point d = p - middle;
            xx += d.x * d.x, xy += d.x * d.y, yy += d.y * d.y;
        }
        const float angle = atan2f(2 * xy, xx - yy) / 2;
        Point way{cosf(angle), sinf(angle)};
        const Point along = list.back() - list.front();
        if (way.x * along.x + way.y * along.y < 0) way = way * -1;
        float most = 0;
        for (Point p : list) most = std::max(most, fabsf((p.x - middle.x) * way.y - (p.y - middle.y) * way.x));
        if (most > STRAIGHT) continue;
        const Point start = list[2] - list[0];
        best = {middle, way, length(along), start * (1 / std::max(length(start), 0.01f))};
    }
    return best;
}

/* Slanted ones meet in a corner, too: a tip, a roof, a tail. What is round turns bit by bit instead. */
struct Tip {
    int at; /* before this side */
    Point place;
    float turn;
};

std::vector<Tip> find_tips(const Path &path) {
    constexpr float TURN = 1.25f, SHORTEST = 2, FAR = 1.1f, BENT = 0.15f;
    const int n = path.points.size();
    std::vector<Tip> all, out;
    if (n < 8 || (path.closed && n < 30)) return out; /* an eye may be as small */
    /* Each of them counts for several corners. */
    std::vector<std::optional<Leg>> legs[2];
    for (auto &way : legs) way.resize(n);
    auto leg = [&](int from, int step) -> const Leg & {
        auto &known = legs[step > 0][(from % n + n) % n];
        if (!known) known = find_leg(path, from, step);
        return *known;
    };
    for (int i = path.closed ? 0 : 4; i < (path.closed ? n : n - 3); i++) {
        /* The one or two in the middle may belong to neither. */
        for (int skip = 0; skip <= 2; skip++) {
            const Leg &a = leg(i - 1, -1);
            if (a.length < SHORTEST) break;
            const Leg &b = leg(i + skip, 1);
            if (b.length < SHORTEST) continue;
            const Point in = a.way * -1;
            const float cross = in.x * b.way.y - in.y * b.way.x, turn = fabsf(atan2f(cross, in.x * b.way.x + in.y * b.way.y));
            if (turn < TURN || turn > 2.7f) continue;
            /* How much of it they turn before they meet. */
            const Point early = a.first * -1;
            const float left = fabsf(atan2f(early.x * b.first.y - early.y * b.first.x, early.x * b.first.x + early.y * b.first.y));
            if (left < turn - BENT) continue;
            const Point d = b.middle - a.middle;
            const Point place = a.middle + in * ((d.x * b.way.y - d.y * b.way.x) / cross);
            const Point c = path.corners[(i + skip / 2) % path.corners.size()];
            if (length(place - c) > FAR) continue;
            all.push_back({(i + skip / 2) % n, place, turn * std::min(a.length + b.length, 8.f) - length(place - c)});
        }
    }
    std::stable_sort(all.begin(), all.end(), [](const Tip &a, const Tip &b) { return a.turn > b.turn; });
    for (const Tip &tip : all) {
        const bool near = std::any_of(out.begin(), out.end(), [&](const Tip &o) {
            const int off = std::abs(o.at - tip.at);
            return std::min(off, path.closed ? n - off : off) < 4;
        });
        if (!near) out.push_back(tip);
    }
    return out;
}

/* In some small pictures only what they are says where they are pointed. From their first corner on: */
struct Known {
    uint32_t outline; /* a number made of the ways that its sides go */
    std::vector<Point> corners;
};
const Known KNOWN[] = {
    {0x0CFD3A8D, {{6, 2.6f}, {6, 11.9f}}}, /* a heart */
    {0xE71F69F1, {{6.5f, 4.6f}, {6.5f, 16}}}, /* a larger one */
    {0xECC952C1, {{10, 3.4f}, {14, 0.7f}, {14, 9.3f}, {10, 6.6f}}}, /* a fish */
    {0xEA14D77B, {{1, -0.5f}, {3, 1.5f}, {3, 0}, {5, 0}, {5, 3.5f}, {8.4f, 7}, {6, 7}, {6, 12}, {-4, 12}, {-4, 7}, {-6.4f, 7}}}, /* a house */
    {0xA984CC13, {{0.5f, 0}, {11.2f, 0}, {12, 0.8f}, {12, 9.2f}, {11.2f, 10}, {0.5f, 10}, {-2.4f, 7}, {-5, 7}, {-5, 3}, {-2.4f, 3}}}, /* a pencil */
    {0xBF698407, {{1, -0.5f}, {1, 6.5f}, {-2.5f, 3}}}, /* and its tip */
    {0x33887563, {{9.8f, 8.2f}, {12, 10.8f}}}, /* a speech bubble */
    {0x28F9B79D, {{0, 0}, {5, 0}, {5, 4}, {8.6f, 4}, {2.5f, 11}, {-3.6f, 4}, {0, 4}}}, /* an arrow */
    {0xC851CBED, {{7, 3.6f}, {12.3f, 7.4f}, {7, 8.2f}, {1.7f, 7.4f}}}, /* a butterfly */
};

const Known *find_known(const Path &path) {
    if (!path.closed || path.corners.size() > 96) return nullptr;
    uint32_t outline = 2166136261u;
    for (size_t i = 0; i < path.corners.size(); i++) {
        const Point way = path.corners[(i + 1) % path.corners.size()] - path.corners[i];
        outline = (outline ^ (way.x > 0 ? 0 : way.y > 0 ? 1 : way.x < 0 ? 2 : 3)) * 16777619u;
    }
    for (const Known &known : KNOWN)
        if (known.outline == outline) return &known;
    return nullptr;
}

void smooth(Path &path, const Land &land) {
    const int n = path.points.size(), corners = path.corners.size();
    std::vector<int> cuts;
    std::vector<std::pair<int, Point>> tips;
    const Known *known = find_known(path);
    auto round = [&](int side) { return !land.colors.empty() && land.has(path.before[side % n]) && land.has(path.behind[side % n]); };
    if (known)
        for (Point corner : known->corners) {
            const Point place = path.corners[0] + corner;
            int nearest = 0;
            for (int i = 1; i < n; i++)
                if (length(path.corners[i] - place) < length(path.corners[nearest] - place)) nearest = i;
            tips.push_back({nearest, place});
        }
    for (int i = 0; i < n && !known; i++)
        if ((i || path.closed) && !round(i) && is_corner(path, i)) cuts.push_back(i);
    if (!known) for (const Tip &tip : find_tips(path)) {
        if (round(tip.at)) continue;
        const bool near = std::any_of(cuts.begin(), cuts.end(), [&](int cut) {
            const int off = std::abs(cut - tip.at);
            return std::min(off, path.closed ? n - off : off) < 3;
        });
        if (!near) tips.push_back({tip.at, tip.place});
    }
    for (const auto &tip : tips) cuts.push_back(tip.first);
    std::sort(cuts.begin(), cuts.end());
    std::vector<Point> list, ways;
    std::vector<float> where;
    auto add = [&](int side) {
        const int i = (side + n) % n;
        list.push_back(path.points[i]);
        ways.push_back(path.corners[(i + 1) % corners] - path.corners[i]);
        where.push_back(side + 0.5f);
    };
    auto end = [&](int corner) {
        Point place = path.corners[corner % corners];
        for (const auto &tip : tips)
            if (tip.first == (path.closed ? corner % n : corner)) place = tip.second;
        list.push_back(place);
        ways.push_back({0, 0});
        where.push_back(corner);
    };
    if (path.closed && cuts.empty()) {
        /* Around once more on both sides, so that the ends do not show. */
        const int more = std::min(n, 24);
        for (int i = -more; i < n + more; i++) add(i);
        list = relax(list, ways, false, false);
        list = {list.begin() + more, list.begin() + more + n};
        where = {where.begin() + more, where.begin() + more + n};
        list.push_back(list.front());
        where.push_back(n + 0.5f);
        draw_curve(path, list, where, true);
        return;
    }
    if (path.closed) cuts.push_back(cuts.front() + n);
    else cuts.insert(cuts.begin(), 0), cuts.push_back(n);
    for (size_t c = 0; c + 1 < cuts.size(); c++) {
        list.clear(), ways.clear(), where.clear();
        end(cuts[c]);
        for (int i = cuts[c]; i < cuts[c + 1]; i++) add(i);
        end(cuts[c + 1]);
        where.back() = cuts[c + 1];
        if (!path.line.empty()) path.line.pop_back(), path.where.pop_back();
        draw_curve(path, relax(list, ways, true, true), where, false);
    }
}

/* What is between two of the land's colors gets as round as it can be. */
void smooth_land(Path &path, const Land &land) {
    const int n = path.points.size();
    if (land.colors.empty() || n < 4) return;
    std::vector<bool> free(n);
    bool any = false;
    for (int i = 0; i < n; i++) any |= free[i] = land.has(path.before[i]) && land.has(path.behind[i]);
    if (!any) return;
    constexpr int TIMES = 7;
    constexpr float FAR = 1.1f;
    const std::vector<Point> given = path.points;
    for (int time = 0; time < TIMES; time++) {
        const std::vector<Point> from = path.points;
        for (int i = 0; i < n; i++) {
            const int a = i ? i - 1 : path.closed ? n - 1 : -1, b = i + 1 < n ? i + 1 : path.closed ? 0 : -1;
            if (!free[i] || a < 0 || b < 0) continue;
            Point to = from[i] * 0.4f + (from[a] + from[b]) * 0.3f;
            const Point off = to - given[i];
            if (const float far = length(off); far > FAR) to = given[i] + off * (FAR / far);
            path.points[i] = to;
        }
    }
}

struct Tracer {
    const Image &image;
    int across; /* corners in a row */
    /* A corner's four sides: to the right, down, left, up. */
    std::vector<uint8_t> used; /* a bit for the one to the right and the one down */
    std::vector<Path> paths;

    static constexpr int DX[] = {1, 0, -1, 0}, DY[] = {0, 1, 0, -1};

    explicit Tracer(const Image &from) : image(from), across(from.width + 1), used(across * (from.height + 1)) {}

    uint32_t color(int x, int y) const {
        return x < 0 || y < 0 || x >= image.width || y >= image.height ? 0 : image.pixels[y * image.width + x];
    }

    /* The colors left and right of the side that goes this way from a corner. */
    uint32_t left(int x, int y, int way) const {
        constexpr int X[] = {0, 0, -1, -1}, Y[] = {-1, 0, 0, -1};
        return color(x + X[way], y + Y[way]);
    }
    uint32_t right(int x, int y, int way) const {
        constexpr int X[] = {0, -1, -1, 0}, Y[] = {0, 0, -1, -1};
        return color(x + X[way], y + Y[way]);
    }
    bool border(int x, int y, int way) const { return left(x, y, way) != right(x, y, way); }

    uint8_t &taken(int x, int y, int way, int &bit) {
        if (way == 2) x--;
        if (way == 3) y--;
        bit = way & 1 ? 2 : 1;
        return used[y * across + x];
    }

    /* The way on for who comes this way into the corner, or -1 if the border ends there. */
    int on(int x, int y, int way) const {
        const int back = way ^ 2;
        int ways[4], count = 0;
        for (int i = 0; i < 4; i++)
            if (border(x, y, i)) ways[count++] = i;
        if (count == 2) return ways[0] == back ? ways[1] : ways[0];
        /* The pixels around it, clockwise from the one between right and down. */
        const uint32_t around[] = {color(x, y), color(x - 1, y), color(x - 1, y - 1), color(x, y - 1)};
        if (count == 3) {
            /* Two of them have a color: the border goes on around the one that differs most. */
            int apart = 0;
            while (border(x, y, apart)) apart++;
            /* The two pixels beside the missing side are one. The others: */
            const int a = (apart + 1) & 3, b = (apart + 2) & 3; /* pixel i is between side i and side i + 1 */
            const uint32_t big = around[apart], one = around[a], two = around[b];
            const int s = distance(big, one), t = distance(big, two), u = distance(one, two);
            int from, to;
            if (std::min(s, t) >= std::min(s, u) && std::min(s, t) >= std::min(t, u)) from = a, to = (b + 1) & 3; /* around big */
            else if (std::min(s, u) >= std::min(t, u)) from = a, to = b;
            else from = b, to = (b + 1) & 3;
            return back == from ? to : back == to ? from : -1;
        }
        if (around[0] == around[2] || around[1] == around[3]) {
            /* Two pixels touch at the corner: the rarer color stays in one piece. */
            bool first = around[0] == around[2];
            if (first && around[1] == around[3]) {
                int zero = 0, one = 0;
                for (int i = -2; i < 2; i++)
                    for (int k = -2; k < 2; k++) zero += color(x + k, y + i) == around[0], one += color(x + k, y + i) == around[1];
                first = zero != one ? zero < one : around[0] < around[1];
            }
            /* Around the pixels that are apart: 1 and 3, or 0 and 2. Pixel i has the sides i and i + 1. */
            const int pixel = first ? 1 : 0;
            for (int p : {pixel, pixel + 2}) {
                if (back == p) return (p + 1) & 3;
                if (back == ((p + 1) & 3)) return p;
            }
        }
        /* Four colors: one border goes on, where they differ most, and the other two end at it. */
        int most = -1, one = 0, two = 0;
        auto apart = [&](int i, int k) { return distance(around[i & 3], around[k & 3]); };
        for (int i = 0; i < 4; i++) {
            const int turn = apart(i, i + 1) + apart(i, i - 1);
            if (turn > most) most = turn, one = i, two = (i + 1) & 3;
        }
        for (int i = 0; i < 2; i++) {
            const int straight = apart(i, i - 1) + apart(i + 1, i + 2);
            if (straight >= most) most = straight, one = i, two = i + 2;
        }
        return back == one ? two : back == two ? one : -1;
    }

    void follow(int x, int y, int way, Path &path) {
        for (;;) {
            int bit;
            uint8_t &mark = taken(x, y, way, bit);
            if (mark & bit) return;
            mark |= bit;
            path.corners.push_back({float(x), float(y)});
            path.points.push_back({x + DX[way] * 0.5f, y + DY[way] * 0.5f});
            path.before.push_back(left(x, y, way));
            path.behind.push_back(right(x, y, way));
            x += DX[way];
            y += DY[way];
            const int next = on(x, y, way);
            if (next < 0) {
                path.corners.push_back({float(x), float(y)});
                path.end[0] = x;
                path.end[1] = y;
                return;
            }
            way = next;
        }
    }

    void run() {
        for (int ends = 1; ends >= 0; ends--) {
            for (int y = 0; y <= image.height; y++) {
                for (int x = 0; x <= image.width; x++) {
                    for (int way = 0; way < (ends ? 4 : 2); way++) {
                        int bit;
                        if ((way == 2 && !x) || (way == 3 && !y) || !border(x, y, way) || taken(x, y, way, bit) & bit) continue;
                        /* First those that begin somewhere. */
                        if (ends && on(x, y, way ^ 2) >= 0) continue;
                        Path path;
                        path.closed = !ends;
                        if (ends) path.start[0] = x, path.start[1] = y;
                        follow(x, y, way, path);
                        paths.push_back(std::move(path));
                    }
                }
            }
        }
    }

    /* Those that end at another border end where that one is now. */
    void join() {
        std::vector<Point> moved(used.size());
        std::vector<uint8_t> there(used.size());
        for (const Path &path : paths) {
            const int n = path.points.size();
            for (size_t k = 0; k < path.line.size(); k++) {
                const float at = path.where[k];
                if (at != floorf(at) || (!path.closed && (at <= 0 || at >= n))) continue;
                const Point c = path.corners[int(at) % n];
                const int number = int(c.y) * across + int(c.x);
                moved[number] = path.line[k];
                there[number] = 1;
            }
        }
        for (Path &path : paths) {
            if (path.closed) continue;
            for (int side = 0; side < 2; side++) {
                const int *c = side ? path.end : path.start, number = c[1] * across + c[0];
                if (!there[number]) continue;
                /* Not only its last point, which would make a bend. */
                const int size = path.line.size(), reach = std::min(size - 1, 10);
                const Point by = moved[number] - Point{float(c[0]), float(c[1])};
                for (int k = 0; k < reach; k++) {
                    Point &p = path.line[side ? size - 1 - k : k];
                    p = p + by * (1 - float(k) / reach);
                }
            }
        }
    }
};

struct Crossing {
    float x;
    uint32_t before, behind;
};
}

namespace {
/* How much of what is around each pixel is too small for borders to say what it is: an icon with shades, tiny writing.
 * 0 to 1. */
std::vector<float> find_details(const Image &image) {
    constexpr int NEAR = 2;
    const int w = image.width, h = image.height;
    std::vector<float> small(w * h), out(w * h);
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            const uint32_t own = image.at(x, y);
            bool solid = false;
            for (int i = 0; i < 4 && !solid; i++) {
                const int u = x + (i & 1) * 2 - 1, v = y + (i >> 1) * 2 - 1;
                if (u < 0 || v < 0 || u >= w || v >= h) solid = !(own >> 24);
                else solid = image.at(u, y) == own && image.at(x, v) == own && image.at(u, v) == own;
            }
            small[y * w + x] = !solid;
        }
    }
    auto spread = [&](std::vector<float> &of, auto &&how) {
        std::vector<float> next(w * h);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) next[y * w + x] = how(of, x, y);
        of = next;
    };
    auto mean = [&](const std::vector<float> &of, int x, int y, int far) {
        float sum = 0;
        for (int v = -far; v <= far; v++)
            for (int u = -far; u <= far; u++)
                if (x + u >= 0 && y + v >= 0 && x + u < w && y + v < h) sum += of[(y + v) * w + x + u];
        return sum / ((far * 2 + 1) * (far * 2 + 1));
    };
    /* Where there is most of it, and from there on as long as there is still much, so that an icon is not half of each. */
    constexpr float MOST = 0.75f, MUCH = 0.5f;
    constexpr int REACH = 10;
    std::vector<int> now, next;
    for (int i = 0; i < w * h; i++) {
        small[i] = small[i] > 0 ? 1 : 0;
        out[i] = 0;
    }
    std::vector<float> share(w * h);
    for (int i = 0; i < w * h; i++)
        if ((share[i] = mean(small, i % w, i / w, NEAR)) > MOST) out[i] = 1, now.push_back(i);
    for (int step = 0; step < REACH && !now.empty(); step++) {
        next.clear();
        for (int i : now) {
            const int x = i % w, y = i / w;
            for (int k = 0; k < 4; k++) {
                const int u = x + (k == 0) - (k == 1), v = y + (k == 2) - (k == 3), n = v * w + u;
                if (u < 0 || v < 0 || u >= w || v >= h || out[n] > 0 || share[n] <= MUCH) continue;
                out[n] = 1;
                next.push_back(n);
            }
        }
        now.swap(next);
    }
    /* A small one with an outline and hardly any colors: the hand. */
    if (w <= 40 && h <= 40) {
        std::vector<uint32_t> colors;
        for (uint32_t c : image.pixels)
            if (c >> 24 && std::find(colors.begin(), colors.end(), c) == colors.end()) colors.push_back(c);
        if (colors.size() <= 4) return std::vector<float>(w * h);
    }
    /* A small picture is either one or the other, but not a tiny one: a face. */
    if (w < 128 && h < 128) {
        size_t there = 0, fine = 0;
        for (int i = 0; i < w * h; i++)
            if (image.pixels[i] >> 24) there++, fine += out[i] > 0;
        if (there >= 500 && fine * 5 < there * 2) return std::vector<float>(w * h);
    }
    /* All of it, with its edge. */
    spread(out, [&](auto &of, int x, int y) { return mean(of, x, y, 2) > 0.01f ? 1.f : 0.f; });
    spread(out, [&](auto &of, int x, int y) { return mean(of, x, y, 1); });
    return out;
}

/* A button: what stands alone and is round, or nearly, or a round one that was moved down a bit for its side. */
struct Round {
    float x, y, wide, high; /* its middle, and from there to its edge */
    float straight; /* half of what it was moved */
    float power; /* 2: an ellipse, more: closer to a box */
    bool bands = false; /* with shades along its edge */
    float to_x = 0, to_y = 0; /* the clock is two of them, the other one so far away */

    /* The middle of the one that is nearer. */
    Point middle(float px, float py) const {
        if (!to_y || one(px - x, py - y) <= one(px - x - to_x, py - y - to_y)) return {x, y};
        return {x + to_x, y + to_y};
    }

    /* How far from its edge, about, and the way along it. */
    float depth(float px, float py, float *along) const {
        const float own = at(px, py);
        const float dx = (at(px + 0.05f, py) - at(px - 0.05f, py)) * 10, dy = (at(px, py + 0.05f) - at(px, py - 0.05f)) * 10;
        const float slope = std::max(hypotf(dx, dy), 1e-4f);
        along[0] = -dy / slope, along[1] = dx / slope;
        return (1 - own) / slope;
    }

    /* Below 1 inside. */
    float at(float px, float py) const {
        const float own = one(px - x, py - y);
        return to_y ? std::min(own, one(px - x - to_x, py - y - to_y)) : own;
    }
    float one(float dx, float dy) const {
        const float v = std::max(fabsf(dy) - straight, 0.f) / (high - straight);
        return powf(powf(fabsf(dx) / wide, power) + powf(v, power), 1 / power);
    }
    /* How much of a small box around it is inside. */
    float cover(float px, float py, float step) const {
        const float own = at(px, py);
        const float dx = (at(px + 0.05f, py) - at(px - 0.05f, py)) * 10, dy = (at(px, py + 0.05f) - at(px, py - 0.05f)) * 10;
        const float slope = std::max(hypotf(dx, dy), 1e-4f);
        return std::clamp((1 - own) / slope / step + 0.5f, 0.f, 1.f);
    }
};

/* The clock: two long ones, one above the other. */
constexpr uint32_t CLOCK_RIM = 0xFF0040A8;

bool find_clock(const Image &image, std::vector<int16_t> &owner, std::vector<float> &details, Round &best) {
    const int w = image.width, h = image.height;
    int x0 = w, y0 = h, x1 = 0, y1 = 0, count = 0;
    for (int i = 0; i < w * h; i++) {
        if (image.pixels[i] != CLOCK_RIM) continue;
        x0 = std::min(x0, i % w), x1 = std::max(x1, i % w + 1), y0 = std::min(y0, i / w), y1 = std::max(y1, i / w + 1);
        count++;
    }
    const int wide = x1 - x0, high = y1 - y0;
    if (count < 120 || wide < 70 || wide > 110 || high < 24 || high > 48) return false;
    std::vector<std::pair<int, int>> rows(high, {x1, x0});
    for (int y = 0; y < high; y++)
        for (int x = x0; x < x1; x++)
            if (image.at(x, y0 + y)) rows[y] = {std::min(rows[y].first, x), x + 1};
    const float most = 2.5f * high;
    float least = most;
    for (float power : {2.f, 2.2f, 2.4f, 2.6f, 2.8f, 3.f})
        for (float tall = high * 0.55f; tall <= high * 0.8f; tall += 0.5f)
            for (float to = -12; to <= 12; to += 0.5f) {
                const float half = (wide - fabsf(to)) / 2, first = to < 0 ? x1 - half : x0 + half;
                float wrong = 0;
                for (int y = 0; y < high && wrong < least; y++) {
                    float left = x1, right = x0;
                    for (int k = 0; k < 2; k++) {
                        const float down = fabsf(y + 0.5f - (k ? high - tall / 2 : tall / 2)) / (tall / 2);
                        if (down >= 1) continue;
                        const float reach = half * powf(1 - powf(down, power), 1 / power), middle = first + k * to;
                        left = std::min(left, middle - reach), right = std::max(right, middle + reach);
                    }
                    wrong += fabsf(left - rows[y].first) + fabsf(right - rows[y].second);
                }
                if (wrong >= least) continue;
                least = wrong;
                best = {first, y0 + tall / 2, half, tall / 2, 0, power, true, to, high - tall};
            }
    if (least >= most) return false;
    for (int i = 0; i < w * h; i++) {
        if (!(image.pixels[i] >> 24)) continue;
        owner[i] = 0;
        float way[2];
        details[i] = std::clamp((4.5f - best.depth(i % w + 0.5f, i / w + 0.5f, way)) / 1.5f, 0.f, 1.f);
    }
    return true;
}

/* The day of the week is cut out of a disc, and what is seen through it is a white one of the same size: nothing of that
 * may be seen around it. */
void clean_clock(Image &image) {
    constexpr uint32_t WHITE = 0xFFF8F8F8;
    if (std::count(image.pixels.begin(), image.pixels.end(), CLOCK_RIM) < 120) return;
    const Image from = image;
    for (int y = 1; y + 1 < image.height; y++)
        for (int x = 1; x + 1 < image.width; x++)
            for (int k = 0; k < 8 && from.at(x, y) == WHITE && image.at(x, y) == WHITE; k++) {
                constexpr int XS[] = {1, -1, 0, 0, 1, 1, -1, -1}, YS[] = {0, 0, 1, -1, 1, -1, 1, -1};
                const uint32_t other = from.at(x + XS[k], y + YS[k]);
                if (other != WHITE && other) image.pixels[y * image.width + x] = other;
            }
}

/* Finds them, and says for each pixel to which one it belongs, or -1. */
std::vector<Round> find_round(const Image &image, std::vector<int16_t> &owner, std::vector<float> &details) {
    constexpr int LEAST = 10, MOST = 48, LONGEST = 100;
    const int w = image.width, h = image.height;
    std::vector<Round> out;
    owner.assign(w * h, -1);
    if (Round clock; find_clock(image, owner, details, clock)) return {clock};
    std::vector<uint8_t> seen(w * h);
    std::vector<int> all;
    for (int start = 0; start < w * h; start++) {
        if (seen[start] || !(image.pixels[start] >> 24)) continue;
        all.assign(1, start);
        seen[start] = 1;
        int x0 = w, y0 = h, x1 = 0, y1 = 0;
        for (size_t i = 0; i < all.size(); i++) {
            const int x = all[i] % w, y = all[i] / w;
            x0 = std::min(x0, x), x1 = std::max(x1, x + 1), y0 = std::min(y0, y), y1 = std::max(y1, y + 1);
            for (int k = 0; k < 4; k++) {
                const int u = x + (k == 0) - (k == 1), v = y + (k == 2) - (k == 3), n = v * w + u;
                if (u < 0 || v < 0 || u >= w || v >= h || seen[n] || !(image.pixels[n] >> 24)) continue;
                seen[n] = 1;
                all.push_back(n);
            }
        }
        const int wide = x1 - x0, high = y1 - y0;
        if (std::min(wide, high) < LEAST || std::max(wide, high) > (wide > high * 2 ? LONGEST : MOST)) continue;
        std::vector<uint8_t> inside(wide * high);
        for (int i : all) inside[(i / w - y0) * wide + i % w - x0] = 1;
        Round best{};
        int least = 1 << 30;
        for (float power : {2.f, 2.3f, 2.7f, 3.2f, 4.f}) {
            for (float straight = 0; straight <= 3; straight += 0.5f) {
                const Round one{(x0 + x1) / 2.f, (y0 + y1) / 2.f, wide / 2.f, high / 2.f, straight, power};
                int wrong = 0;
                for (int y = 0; y < high; y++)
                    for (int x = 0; x < wide; x++) wrong += (one.at(x0 + x + 0.5f, y0 + y + 0.5f) < 1) != inside[y * wide + x];
                if (wrong < least) least = wrong, best = one;
            }
        }
        /* A box that has round corners and a long one with round ends fit too, but they are drawn well as they are. */
        const int sides = wide + high;
        const bool lengthy = wide > high * 2 && best.power < 2.8f && least <= 0.15f * sides;
        if (!lengthy && (least > (sides < 48 ? 0.12f : 0.3f) * sides || best.power > 3.5f || std::max(wide, high) > 1.4f * std::min(wide, high))) continue;
        const int number = out.size();
        for (int i : all) owner[i] = number;
        /* One with shades on its edge would get dents where they change. */
        std::vector<uint32_t> edge;
        for (int i : all) {
            const int x = i % w, y = i / w;
            const bool last = !x || !y || x + 1 == w || y + 1 == h || owner[i - 1] != number || owner[i + 1] != number ||
                              owner[i - w] != number || owner[i + w] != number;
            if (last && std::find(edge.begin(), edge.end(), image.pixels[i]) == edge.end()) edge.push_back(image.pixels[i]);
        }
        const bool shades = edge.size() >= 4 && std::max(wide, high) <= 24;
        best.bands = lengthy || shades;
        if (best.bands)
            for (int i = 0; i < w * h; i++)
                if (owner[i] == number) details[i] = 1;
        out.push_back(best);
    }
    return out;
}

/* What is on their edge only here and there went over into what was behind them: it gets the color beside it. */
void clean_edge(Image &image, const std::vector<int16_t> &owner, const std::vector<Round> &rounds, const std::vector<float> &details) {
    const int w = image.width, h = image.height;
    struct Color {
        int16_t owner;
        uint32_t color;
        int count;
    };
    std::vector<Color> colors;
    std::vector<int> edge, all(rounds.size());
    for (int i = 0; i < w * h; i++) {
        const int own = owner[i], x = i % w, y = i / w;
        if (own < 0 || details[i] >= 1) continue;
        if (x && y && x + 1 < w && y + 1 < h && owner[i - 1] == own && owner[i + 1] == own && owner[i - w] == own && owner[i + w] == own) continue;
        edge.push_back(i);
        all[own]++;
        auto it = std::find_if(colors.begin(), colors.end(), [&](const Color &c) { return c.owner == own && c.color == image.pixels[i]; });
        if (it == colors.end()) colors.push_back({int16_t(own), image.pixels[i], 1});
        else it->count++;
    }
    /* A ring that is only a pixel wide is broken up by others that are half there. */
    std::vector<uint32_t> thin(rounds.size());
    for (size_t one = 0; one < rounds.size(); one++) {
        std::vector<std::pair<float, uint32_t>> turn;
        for (int i : edge)
            if (owner[i] == int(one)) turn.push_back({atan2f(i / w + 0.5f - rounds[one].y, i % w + 0.5f - rounds[one].x), image.pixels[i]});
        std::sort(turn.begin(), turn.end());
        const Color *most = nullptr;
        for (const Color &c : colors)
            if (c.owner == int(one) && (!most || c.count > most->count)) most = &c;
        int changes = 0;
        for (size_t i = 0; most && i < turn.size(); i++)
            changes += (turn[i].second == most->color) != (turn[(i + 1) % turn.size()].second == most->color);
        if (most && changes >= 8 && most->count * 4 >= all[one]) thin[one] = most->color;
    }
    const Image from = image;
    for (int i : edge) {
        const int own = owner[i];
        const Round &round = rounds[own];
        auto rare = [&](int at) {
            return std::any_of(colors.begin(), colors.end(), [&](const Color &c) {
                return c.owner == own && c.color == from.pixels[at] && c.count * 5 < all[own];
            });
        };
        const float dx = round.x - (i % w + 0.5f), dy = round.y - (i / w + 0.5f), far = std::max(fabsf(dx), fabsf(dy));
        auto further = [&](int steps) { return i + int(roundf(dy / far * steps)) * w + int(roundf(dx / far * steps)); };
        const int next = further(1);
        /* A ring around it: what is beyond that is only half there. */
        const Color *ring = nullptr;
        for (const Color &c : colors)
            if (c.owner == own && (!ring || c.count > ring->count)) ring = &c;
        if (from.pixels[i] != ring->color && thin[own] == ring->color) {
            image.pixels[i] = ring->color;
            /* The one within may be such a mixed one, too. */
            const bool mixed = from.pixels[next] != ring->color && std::any_of(colors.begin(), colors.end(), [&](const Color &c) {
                return c.owner == own && c.color == from.pixels[next];
            });
            if (mixed && std::find(edge.begin(), edge.end(), next) == edge.end()) image.pixels[next] = from.pixels[further(3)];
            continue;
        }
        if (ring->count * 5 >= all[own] * 2 && from.pixels[i] != ring->color) {
            if (from.pixels[next] == ring->color || from.pixels[further(2)] == ring->color) {
                image.pixels[i] = ring->color;
                if (from.pixels[next] != ring->color) image.pixels[next] = ring->color;
                continue;
            }
        }
        if (!rare(i)) continue;
        /* There may be two of them in a row. */
        if (rare(next)) image.pixels[i] = image.pixels[next] = from.pixels[further(2)];
        else image.pixels[i] = from.pixels[next];
    }
}

/* The rings of the slots, on what most of the picture is: like the ones of the buttons. */
void clean_slots(Image &image) {
    constexpr int LEAST = 14, MOST = 40;
    const int w = image.width, h = image.height;
    if (w < 256) return;
    std::vector<uint32_t> sorted = image.pixels;
    std::sort(sorted.begin(), sorted.end());
    uint32_t paper = 0;
    size_t most = 0;
    for (size_t i = 0, k; i < sorted.size(); i = k) {
        for (k = i; k < sorted.size() && sorted[k] == sorted[i]; k++) {}
        if (sorted[i] >> 24 && k - i > most) most = k - i, paper = sorted[i];
    }
    if (!most) return;
    std::vector<uint8_t> seen(w * h);
    std::vector<int> all, edge;
    for (int start = 0; start < w * h; start++) {
        if (seen[start] || image.pixels[start] == paper || !(image.pixels[start] >> 24)) continue;
        all.assign(1, start);
        edge.clear();
        seen[start] = 1;
        int x0 = w, y0 = h, x1 = 0, y1 = 0;
        for (size_t i = 0; i < all.size(); i++) {
            const int x = all[i] % w, y = all[i] / w;
            x0 = std::min(x0, x), x1 = std::max(x1, x + 1), y0 = std::min(y0, y), y1 = std::max(y1, y + 1);
            bool last = false;
            for (int k = 0; k < 4; k++) {
                const int u = x + (k == 0) - (k == 1), v = y + (k == 2) - (k == 3), n = v * w + u;
                if (u < 0 || v < 0 || u >= w || v >= h) continue;
                last |= image.pixels[n] == paper;
                if (seen[n] || image.pixels[n] == paper || !(image.pixels[n] >> 24)) continue;
                seen[n] = 1;
                all.push_back(n);
            }
            if (last) edge.push_back(all[i]);
        }
        const int wide = x1 - x0, high = y1 - y0;
        if (std::min(wide, high) < LEAST || std::max(wide, high) > MOST || std::abs(wide - high) > 2) continue;
        const Round round{(x0 + x1) / 2.f, (y0 + y1) / 2.f, wide / 2.f, high / 2.f, 0, 2};
        std::vector<std::pair<float, int>> turn;
        for (int i : edge) {
            /* Within one, there may be some of the paper, too. */
            const float at = round.at(i % w + 0.5f, i / w + 0.5f);
            if (at > 0.8f) turn.push_back({atan2f(i / w + 0.5f - round.y, i % w + 0.5f - round.x), i});
        }
        int outside = 0;
        for (int i : all) outside += round.at(i % w + 0.5f, i / w + 0.5f) > 1.04f;
        if (outside > (wide + high) / 6 || int(turn.size()) < wide * 2) continue;
        std::sort(turn.begin(), turn.end());
        std::vector<uint32_t> mixed;
        uint32_t ring = 0;
        int count = 0, changes = 0;
        for (auto &[angle, i] : turn) {
            const uint32_t c = image.pixels[i];
            const int same = std::count_if(turn.begin(), turn.end(), [&](const auto &o) { return image.pixels[o.second] == c; });
            if (same > count) count = same, ring = c;
            if (std::find(mixed.begin(), mixed.end(), c) == mixed.end()) mixed.push_back(c);
        }
        for (size_t i = 0; i < turn.size(); i++)
            changes += (image.pixels[turn[i].second] == ring) != (image.pixels[turn[(i + 1) % turn.size()].second] == ring);
        if (changes < 8 || count * 4 < int(turn.size())) continue;
        std::erase(mixed, ring);
        for (auto &[angle, i] : turn) image.pixels[i] = ring;
        const Image from = image;
        for (int i : all) {
            const uint32_t c = from.pixels[i];
            if (c == ring || round.at(i % w + 0.5f, i / w + 0.5f) < 0.6f || std::find(mixed.begin(), mixed.end(), c) == mixed.end()) continue;
            /* What is beside it, the furthest out. */
            float best = 0;
            for (int k = 0; k < 9; k++) {
                const int n = i + (k / 3 - 1) * w + k % 3 - 1;
                const uint32_t other = from.pixels[n];
                const float at = round.at(n % w + 0.5f, n / w + 0.5f);
                if (other == ring || other == paper || at <= best || std::find(mixed.begin(), mixed.end(), other) != mixed.end()) continue;
                best = at;
                image.pixels[i] = other;
            }
        }
    }
}

/* Puts their colors a bit further out than their edge, which is cut out later. */
void widen(Image &image, std::vector<int16_t> &owner) {
    constexpr int OUT = 3, EMPTY = 2; /* nothing may be left of them beyond that */
    const int w = image.width, h = image.height;
    std::vector<std::pair<int, int>> more;
    for (int step = 0; step < OUT + EMPTY; step++) {
        more.clear();
        for (int i = 0; i < w * h; i++) {
            if (owner[i] >= 0 || image.pixels[i] >> 24) continue;
            for (int k = 0; k < 8; k++) {
                constexpr int XS[] = {1, -1, 0, 0, 1, 1, -1, -1}, YS[] = {0, 0, 1, -1, 1, -1, 1, -1};
                const int u = i % w + XS[k], v = i / w + YS[k];
                if (u < 0 || v < 0 || u >= w || v >= h || owner[v * w + u] < 0) continue;
                more.push_back({i, v * w + u});
                break;
            }
        }
        for (auto &[to, from] : more) {
            if (step < OUT) image.pixels[to] = image.pixels[from];
            owner[to] = owner[from];
        }
    }
}

/* The pixels go over into each other. */
struct Soft {
    const Image &image;
    int size;
    std::vector<float> weights; /* four for each place within a pixel */

    Soft(const Image &from, int by) : image(from), size(by), weights(by * 4) {
        for (int i = 0; i < size; i++) {
            const float t = place(i) - floorf(place(i));
            const float at[] = {1 + t, t, 1 - t, 2 - t};
            for (int k = 0; k < 4; k++) {
                const float d = at[k];
                weights[i * 4 + k] = d < 1 ? (7 * d * d * d - 12 * d * d + 16 / 3.f) / 6
                                           : (-7 / 3.f * d * d * d + 12 * d * d - 20 * d + 32 / 3.f) / 6;
            }
        }
    }
    float place(int i) const { return (i + 0.5f) / size - 0.5f; }

    void at(int x, int y, float *out) const {
        const int x0 = x / size + (place(x % size) < 0 ? -1 : 0), y0 = y / size + (place(y % size) < 0 ? -1 : 0);
        const float *across = &weights[x % size * 4], *down = &weights[y % size * 4];
        std::fill(out, out + 4, 0.f);
        for (int v = 0; v < 4; v++) {
            for (int u = 0; u < 4; u++) {
                const int px = std::clamp(x0 + u - 1, 0, image.width - 1), py = std::clamp(y0 + v - 1, 0, image.height - 1);
                const uint32_t c = image.at(px, py);
                for (int k = 0; k < 4; k++) {
                    const float value = c >> 24 ? part(c, k) : 0;
                    out[k] += value * across[u] * down[v];
                }
            }
        }
        out[3] = std::clamp(out[3], 0.f, 255.f);
        for (int k = 0; k < 3; k++) out[k] = std::clamp(out[k], 0.f, out[3]);
    }
};
}

namespace {
/* The shades along an edge are stairs, too: the mean of what is beside each place at the same distance from it. */
bool follow_edge(const Soft &soft, const Round &round, int x, int y, int size, float *out) {
    constexpr float DEEP = 4.5f, STEP = 0.75f;
    constexpr int STEPS = 9;
    const float px = (x + 0.5f) / size, py = (y + 0.5f) / size;
    float way[2];
    const float depth = round.depth(px, py, way);
    if (depth > DEEP || depth < -1.5f) return false;
    const float level = std::min(round.at(px, py), 0.999f);
    float sum[4] = {}, all = 0;
    for (int side = -1; side <= 1; side += 2) {
        float qx = px, qy = py;
        for (int k = side < 0 ? 0 : 1; k <= STEPS; k++) {
            if (k) {
                float now[2];
                round.depth(qx, qy, now);
                qx += now[0] * STEP * side, qy += now[1] * STEP * side;
                /* Back to where it is as far from the edge. */
                const float by = level / std::max(round.at(qx, qy), 1e-3f);
                const Point middle = round.middle(qx, qy);
                qx = middle.x + (qx - middle.x) * by, qy = middle.y + (qy - middle.y) * by;
            }
            const float much = 1 - float(k) / (STEPS + 1);
            float one[4];
            soft.at(std::clamp(int(qx * size), 0, soft.image.width * size - 1), std::clamp(int(qy * size), 0, soft.image.height * size - 1), one);
            for (int i = 0; i < 4; i++) sum[i] += one[i] * much;
            all += much;
        }
    }
    /* Further in it goes over into the picture as it is. */
    float own[4];
    soft.at(x, y, own);
    const float share = std::clamp((DEEP - depth) / 1.5f, 0.f, 1.f);
    for (int i = 0; i < 4; i++) out[i] = own[i] + (sum[i] / all - own[i]) * share;
    return true;
}
}

namespace {
/* The keyboard's pencil and the money bag, drawn anew: their outlines are one pixel wide and half of it is between two
 * colors. In the game's pixels, from the first pixel of the pencil's tip and of the bag's top on. */
struct Stroke {
    uint32_t color;
    float wide; /* 0: filled */
    bool round; /* a curve through the points */
    std::vector<Point> points;
};
constexpr uint32_t rgb(int r, int g, int b) { return 0xFF000000u | b << 16 | g << 8 | r; }
constexpr uint32_t PEN_TIP = rgb(0, 152, 8);
/* The first one is its outline: nothing but the last ones goes beyond it. */
const std::vector<Point> PEN_OUTLINE = {{11.2f, -30.4f}, {15, -31.2f}, {19.5f, -30.9f}, {23.5f, -29.3f}, {27.3f, -25.9f}, {29.6f, -21.8f},
    {29.7f, -18}, {28.2f, -14.4f}, {24.5f, -8}, {20.6f, -1.2f}, {18, 2.6f}, {14.4f, 4.6f}, {9.6f, 6}, {4.4f, 7},
    {1.5f, 7}, {0.2f, 4.6f}, {-0.9f, 0.2f}, {-1.5f, -4.8f}, {-1.1f, -10.2f}, {1.4f, -15}, {5, -22}, {8.4f, -28}};
const Stroke PEN[] = {
    {rgb(16, 224, 160), 0, false, {{-3, -34}, {33, -34}, {33, 10}, {-3, 10}}},
    {rgb(24, 200, 136), 0, true, {{20.5f, -33}, {18, -25}, {14, -17}, {10.5f, -9}, {9, -3}, {20, 0}, {34, -12}, {34, -33}}},
    {rgb(16, 184, 120), 0, true, {{27, -31}, {24, -23}, {20, -15}, {16.5f, -7}, {15, 0}, {24, 0}, {36, -14}, {34, -30}}},
    /* the wood */
    {rgb(232, 200, 104), 0, true, {{-4, -10.4f}, {2, -10}, {7, -8.8f}, {11, -6.6f}, {14.5f, -4.9f}, {16, -4.6f}, {20, 2}, {16, 9}, {-4, 9}}},
    {rgb(208, 184, 120), 0, true, {{8.6f, -8}, {11, -6.6f}, {14.5f, -4.9f}, {16, -4.6f}, {20, 2}, {16, 9}, {4, 9}, {4.6f, 2}, {6.6f, -3}}},
    {rgb(184, 160, 96), 0, true, {{14.6f, -5}, {16, -4.6f}, {23, 0}, {16, 9}, {8, 9}, {9.5f, 2}, {12, -2}}},
    /* the spots */
    {rgb(208, 184, 120), 0, true, {{16.6f, -5}, {18.2f, -8.2f}, {20.6f, -10.4f}, {23.4f, -10.4f}, {25, -9}, {26, -4}, {20, 1}, {17, -1.6f}}},
    {rgb(232, 200, 104), 0, true, {{17.2f, -6}, {18.6f, -8.4f}, {20.6f, -9.9f}, {21, -8.6f}, {19, -6}}},
    {rgb(208, 184, 120), 0, true, {{25, -20.5f}, {25.8f, -23.6f}, {28, -24.8f}, {31, -22}, {31, -16.8f}, {27.6f, -16.8f}, {25.4f, -18}}},
    {rgb(248, 248, 248), 0, true, {{7, -26}, {11.6f, -31}, {13.4f, -30}, {11.6f, -26.6f}, {8.6f, -24.6f}}},
    {rgb(248, 248, 248), 0, true, {{-2, -10.6f}, {3.4f, -18}, {5.2f, -17}, {4.4f, -14}, {2, -11.2f}}},
    {rgb(240, 240, 200), 0, true, {{15.3f, -23.4f}, {18.6f, -22}, {20, -18.7f}, {18.6f, -15.4f}, {15.3f, -14}, {12, -15.4f}, {10.7f, -18.7f}, {12, -22}}},
    {rgb(224, 224, 184), 0, true, {{17.6f, -22.7f}, {19.5f, -20.6f}, {20, -18.2f}, {18.6f, -15.4f}, {15.6f, -14.1f}, {16.6f, -17}}},
    /* the lead */
    {PEN_TIP, 0, true, {{-4, -0.6f}, {0, -0.6f}, {4, -0.2f}, {7.4f, 1.6f}, {10.6f, 5}, {10, 9}, {-4, 9}}},
    {rgb(16, 24, 8), 0.9f, true, {{-1, -0.7f}, {1.6f, -0.7f}, {4.4f, -0.1f}, {7.6f, 1.8f}, {10.4f, 5}}},
};

/* The bag in the inventory. The one above a price is smaller. */
constexpr uint32_t BAG_LINE = rgb(144, 80, 136), BAG_TOP = rgb(72, 24, 72), GOLD = rgb(240, 200, 112), CREAM = rgb(248, 232, 192),
                   OLIVE = rgb(192, 176, 64);
const std::vector<Point> BAG_OUTLINE = {{-2.2f, 4.2f}, {1.2f, 4.4f}, {2.6f, 6.6f}, {4.4f, 9.2f}, {6, 11.4f}, {6.9f, 13.6f}, {6.4f, 15.8f}, {4.4f, 17},
    {-1, 17.2f}, {-5.8f, 17}, {-8, 15.8f}, {-9, 13.4f}, {-8.8f, 10.6f}, {-7.2f, 8.2f}, {-4.8f, 6}};
const std::vector<Point> TOP_OUTLINE = {{-1.9f, 3.8f}, {-1.3f, 1.7f}, {0.3f, 0}, {3, 0}, {5.2f, 1.6f}, {5.4f, 3.4f}, {4, 4.7f}, {2, 5.1f}, {-0.4f, 5}};
const Stroke BAG[] = {
    {GOLD, 0, false, {{-10, -1}, {8, -1}, {8, 18}, {-10, 18}}},
    {CREAM, 0, true, {{-8.6f, 14}, {-8.4f, 10.4f}, {-6.4f, 8}, {-3, 5.4f}, {-1.6f, 6.4f}, {-3.2f, 8.4f}, {-4.4f, 11}, {-4.8f, 13.6f}, {-6.6f, 14.8f}}},
    {OLIVE, 0, true, {{0.6f, 5}, {3.4f, 7}, {7, 12}, {7, 17}, {-1, 18}, {-9, 17}, {-7.4f, 14.8f}, {-3, 15.2f}, {2, 15}, {4.4f, 13.4f}, {4.2f, 11}, {2.6f, 8.4f}}},
    {BAG_LINE, 0, false, {{0.4f, 7.7f}, {1.35f, 10.2f}, {4, 10.3f}, {1.9f, 12}, {2.65f, 14.6f}, {0.4f, 13.1f}, {-1.85f, 14.6f}, {-1.1f, 12}, {-3.2f, 10.3f}, {-0.55f, 10.2f}}},
};
const Stroke TOP[] = {
    {OLIVE, 0, false, {{-3, -1}, {7, -1}, {7, 6}, {-3, 6}}},
    {GOLD, 0, true, {{-2, 5}, {-1.6f, 1.4f}, {0.4f, -1}, {3.6f, 0}, {4, 1.8f}, {2.4f, 3.4f}, {0.6f, 5}}},
    {CREAM, 0, true, {{-1.4f, 3.8f}, {-0.8f, 1.8f}, {0.5f, 0.4f}, {2.2f, 0.7f}, {2, 1.9f}, {0.8f, 3}, {-0.4f, 4.4f}}},
};

/* One thing of a drawing: what is within its outline. */
struct Part {
    std::vector<Point> outline;
    uint32_t color;
    float line;
    std::vector<Stroke> strokes;
};
struct Drawing {
    const std::vector<Part> *parts;
    float x, y, wide, high; /* where, and how large */
    float edge; /* so far around it the game's is taken out */
};

std::vector<Point> bend(const std::vector<Point> &p, bool closed) {
    std::vector<Point> out;
    const int n = p.size();
    auto at = [&](int i) { return closed ? p[(i + n) % n] : p[std::clamp(i, 0, n - 1)]; };
    for (int i = 0; i < (closed ? n : n - 1); i++)
        for (int k = 0; k < 8; k++) {
            const Point a = at(i - 1), b = at(i), c = at(i + 1), d = at(i + 2);
            const float t = k / 8.f, u = t * t, v = u * t;
            out.push_back((b * 2 + (c - a) * t + (a * 2 - b * 5 + c * 4 - d) * u + (b * 3 - a - c * 3 + d) * v) * 0.5f);
        }
    if (!closed) out.push_back(p.back());
    return out;
}

bool is_inside(const std::vector<Point> &p, float x, float y) {
    bool in = false;
    for (size_t i = 0, k = p.size() - 1; i < p.size(); k = i++)
        if ((p[i].y > y) != (p[k].y > y) && x < (p[k].x - p[i].x) * (y - p[i].y) / (p[k].y - p[i].y) + p[i].x) in = !in;
    return in;
}

float how_far(const std::vector<Point> &p, float x, float y, bool closed) {
    float best = 1e9f;
    for (size_t i = closed ? 0 : 1, k = closed ? p.size() - 1 : 0; i < p.size(); k = i++) {
        const Point d = p[i] - p[k];
        const float t = std::clamp(((x - p[k].x) * d.x + (y - p[k].y) * d.y) / std::max(d.x * d.x + d.y * d.y, 1e-6f), 0.f, 1.f);
        best = std::min(best, hypotf(x - p[k].x - d.x * t, y - p[k].y - d.y * t));
    }
    return best;
}

/* The figures on the pictures of money: 3 x 5 pixels each, on something dark. */
struct Figure {
    int x, y, number;
    uint32_t color, paper;
    bool sure = false;
};
constexpr const char *FIGURES[] = {"####.##.##.####", "#..#..#..#..#..", "###..#####..###", "###..####..####", "#.##.####..#..#",
                                   "####..###..####", "####..####.####", "###..#..#..#..#", "####.#####.####", "####.####..#..#", "####.####..####"};
/* The middle of their lines. */
const std::vector<Point> FIGURE_LINES[][2] = {
    {{{1.5f, 0.5f}, {2.4f, 1.2f}, {2.4f, 3.8f}, {1.5f, 4.5f}, {0.6f, 3.8f}, {0.6f, 1.2f}, {1.5f, 0.5f}}, {}},
    {{{-0.3f, 1.3f}, {0.6f, 0.5f}, {0.6f, 4.5f}}, {}},
    {{{0.5f, 1.2f}, {1.5f, 0.5f}, {2.4f, 1.4f}, {0.5f, 4.5f}, {2.5f, 4.5f}}, {}},
    {{{0.5f, 0.5f}, {2.3f, 0.5f}, {1.4f, 2.1f}, {2.4f, 3.2f}, {1.5f, 4.5f}, {0.5f, 4.1f}}, {}},
    {{{2.0f, 4.5f}, {2.0f, 0.5f}, {0.4f, 3.3f}, {2.7f, 3.3f}}, {}},
    {{{2.4f, 0.5f}, {0.7f, 0.5f}, {0.6f, 2.2f}, {1.7f, 2.0f}, {2.5f, 3.2f}, {1.6f, 4.5f}, {0.5f, 4.2f}}, {}},
    {{{2.2f, 0.6f}, {0.9f, 1.6f}, {0.6f, 3.3f}, {1.5f, 4.5f}, {2.4f, 3.3f}, {1.5f, 2.2f}, {0.7f, 3.0f}}, {}},
    {{{0.5f, 0.5f}, {2.5f, 0.5f}, {1.2f, 4.5f}}, {}},
    {{{1.5f, 0.5f}, {2.3f, 1.4f}, {1.5f, 2.3f}, {0.7f, 1.4f}, {1.5f, 0.5f}}, {{1.5f, 2.3f}, {2.5f, 3.4f}, {1.5f, 4.5f}, {0.5f, 3.4f}, {1.5f, 2.3f}}},
    {{{2.3f, 2.0f}, {1.5f, 2.8f}, {0.6f, 1.7f}, {1.5f, 0.5f}, {2.4f, 1.7f}, {2.1f, 3.4f}, {0.8f, 4.4f}}, {}},
};

std::vector<Figure> find_figures(const Image &image) {
    std::vector<Figure> out;
    auto light = [](uint32_t c) { return part(c, 0) * 3 + part(c, 1) * 6 + part(c, 2); };
    for (int y = 1; y + 6 <= image.height; y++)
        for (int x = 1; x + 4 <= image.width; x++) {
            const uint32_t color = image.at(x, y), paper = image.at(x - 1, y);
            if (color == paper || !(color >> 24) || !(paper >> 24) || light(paper) > 700 || light(color) < light(paper) + 500) continue;
            /* a one with a stroke on its left */
            bool one = true;
            for (int v = -1; v <= 5 && one; v++)
                for (int u = -2; u <= 1 && one; u++) {
                    if (u == -2 && (v < 1 || v > 2)) continue;
                    const uint32_t there = image.at(std::max(x + u, 0), y + v);
                    one = (there == color) == ((u == 0 && v >= 0 && v < 5) || (u == -1 && v == 1)) && (there == color || there == paper);
                }
            if (one) {
                out.push_back({x, y, 1, color, paper, true});
                continue;
            }
            for (int i = 0; i < int(std::size(FIGURES)); i++) {
                const int wide = i == 1 ? 1 : 3;
                bool same = true;
                int others = 0; /* what it is on may end in a corner of it */
                for (int v = -1; v <= 5 && same; v++)
                    for (int u = -1; u <= wide && same; u++) {
                        const bool ink = u >= 0 && u < wide && v >= 0 && v < 5 && FIGURES[i][v * 3 + u] == '#';
                        const uint32_t there = image.at(x + u, y + v);
                        same = (there == color) == ink;
                        others += !ink && there != paper;
                    }
                same &= others <= 5;
                if (!same) continue;
                out.push_back({x, y, i == 10 ? 9 : i, color, paper});
                break;
            }
        }
    /* A one is only a line: there has to be another figure beside it. */
    const std::vector<Figure> all = out;
    std::erase_if(out, [&](const Figure &f) {
        return f.number == 1 && !f.sure && std::none_of(all.begin(), all.end(), [&](const Figure &o) {
            return o.number != 1 && o.y == f.y && o.color == f.color && std::abs(o.x - f.x) <= 8;
        });
    });
    return out;
}

void draw(std::vector<uint32_t> &out, const Image &image, int size, const Figure &f) {
    constexpr float LINE = 0.95f;
    const int wide = image.width * size;
    std::vector<Point> lines[2];
    for (int i = 0; i < 2; i++)
        if (!FIGURE_LINES[f.number][i].empty()) lines[i] = f.number == 1 || f.number == 4 || f.number == 7 ? FIGURE_LINES[f.number][i] : bend(FIGURE_LINES[f.number][i], false);
    for (int y = f.y * size - size / 2; y < (f.y + 5) * size + size / 2; y++)
        for (int x = f.x * size - size / 2; x < (f.x + 3) * size + size / 2; x++) {
            float far = 1e9f;
            for (const auto &line : lines)
                if (!line.empty()) far = std::min(far, how_far(line, (x + 0.5f) / size - f.x, (y + 0.5f) / size - f.y, false));
            const float much = std::clamp((LINE / 2 - far) * size + 0.5f, 0.f, 1.f);
            if (much <= 0) continue;
            uint32_t &to = out[y * wide + x], c = 0;
            for (int k = 0; k < 4; k++) c |= uint32_t(part(to, k) + (part(f.color, k) - part(to, k)) * much + 0.5f) << (k * 8);
            to = c;
        }
}

/* Small pictures with many colors: borders between two colors that go up or down like stairs get slopes, each time it
 * is made twice as large. */
struct Fine {
    static constexpr int TIMES = 8;
    Image image;

    explicit Fine(const Image &from) : image(from) {
        for (int times = 1; times < TIMES; times *= 2) {
            const Image before = std::move(image);
            const int w = before.width, h = before.height;
            image = {std::vector<uint32_t>(size_t(w) * h * 4), w * 2, h * 2};
            auto at = [&](int x, int y) { return before.at(std::clamp(x, 0, w - 1), std::clamp(y, 0, h - 1)); };
            auto alike = [](uint32_t a, uint32_t b) {
                return a == b || (a >> 24 && b >> 24 && std::abs(part(a, 0) - part(b, 0)) + std::abs(part(a, 1) - part(b, 1)) * 2 + std::abs(part(a, 2) - part(b, 2)) < 60);
            };
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++) {
                    const uint32_t own = at(x, y), up = at(x, y - 1), left = at(x - 1, y), right = at(x + 1, y), down = at(x, y + 1);
                    uint32_t *to = &image.pixels[size_t(y) * w * 4 + x * 2];
                    if (up == down || left == right) {
                        to[0] = to[1] = to[w * 2] = to[w * 2 + 1] = own;
                        continue;
                    }
                    const uint32_t sides[4][4] = {{up, left, right, down}, {up, right, left, down}, {down, left, right, up}, {down, right, left, up}};
                    for (int k = 0; k < 4; k++) {
                        const uint32_t a = sides[k][0], b = sides[k][1], c = sides[k][2], d = sides[k][3];
                        const bool slope = alike(a, b) && !alike(a, c) && !alike(b, d) && !alike(a, own);
                        to[k / 2 * w * 2 + k % 2] = slope ? a : own;
                    }
                }
        }
    }

    /* The mean of what is in a pixel of the larger picture, and a bit around it. */
    void at(int x, int y, int size, float *out) const {
        const float middle_x = (x + 0.5f) * TIMES / size, middle_y = (y + 0.5f) * TIMES / size, reach = std::max(0.5f * TIMES / size, 0.5f) + 0.9f;
        std::fill(out, out + 4, 0.f);
        float all = 0;
        for (int v = std::max(int(middle_y - reach), 0); v < std::min(int(ceilf(middle_y + reach)), image.height); v++)
            for (int u = std::max(int(middle_x - reach), 0); u < std::min(int(ceilf(middle_x + reach)), image.width); u++) {
                const float much = std::max(reach - fabsf(u + 0.5f - middle_x), 0.f) * std::max(reach - fabsf(v + 0.5f - middle_y), 0.f);
                const uint32_t c = image.at(u, v);
                all += much;
                if (c >> 24)
                    for (int k = 0; k < 4; k++) out[k] += part(c, k) * much;
            }
        for (int k = 0; k < 4 && all > 0; k++) out[k] /= all;
    }
};

/* The first pixel of its tip, which has the same ones around it wherever it is. */
bool find_pen(const Image &image, int &px, int &py) {
    constexpr int WIDTHS[] = {4, 6, 8, 8, 7}; /* so many of the color in the first rows, about */
    for (int y = 32; y + 8 < image.height; y++)
        for (int x = 4; x + 32 < image.width; x++) {
            if (image.at(x, y) != PEN_TIP || image.at(x - 1, y) == PEN_TIP || image.at(x, y - 1) == PEN_TIP) continue;
            int off = 0;
            for (int row = 0; row < 5; row++) {
                int count = 0;
                for (int i = -1; i < 12; i++) count += image.at(x + i, y + row) == PEN_TIP;
                off += std::abs(count - WIDTHS[row]);
            }
            /* The wood above it, and its cloth. */
            if (off > 5 || image.at(x + 1, y - 5) != rgb(232, 200, 104) || image.at(x + 6, y - 16) != rgb(16, 224, 160)) continue;
            px = x, py = y;
            return true;
        }
    return false;
}

const std::vector<Part> &pen_parts() {
    static const std::vector<Part> parts = {{bend(PEN_OUTLINE, true), rgb(16, 24, 8), 1.15f, {std::begin(PEN), std::end(PEN)}}};
    return parts;
}

const std::vector<Part> &bag_parts() {
    static const std::vector<Part> parts = {{bend(BAG_OUTLINE, true), BAG_LINE, 0.95f, {std::begin(BAG), std::end(BAG)}},
                                            {bend(TOP_OUTLINE, true), BAG_TOP, 0.95f, {std::begin(TOP), std::end(TOP)}}};
    return parts;
}

/* Its top is dark, and has the same pixels at each size. */
void find_bags(const Image &image, std::vector<Drawing> &out) {
    for (int y = 0; y + 14 < image.height; y++)
        for (int x = 9; x + 6 < image.width; x++) {
            const uint32_t dark = image.at(x, y);
            if (!(dark >> 24) || part(dark, 0) > 84 || part(dark, 1) > 36 || part(dark, 2) > 84 || part(dark, 2) < 56) continue;
            auto is = [&](int u, int v) { return image.at(x + u, y + v) == dark; };
            if (is(-1, 0) || !is(1, 0) || !is(2, 0) || is(3, 0) || !is(-1, 1) || is(0, 1) || is(1, 1) || is(2, 1) || !is(3, 1)) continue;
            const bool small = is(-2, 2) && is(4, 2), large = is(-1, 2) && is(5, 2);
            if (small == large) continue;
            if (small) out.push_back({&bag_parts(), float(x) - 0.1f, float(y), 0.86f, 0.87f, 0.7f});
            else out.push_back({&bag_parts(), float(x), float(y), 1, 1, 0.7f});
        }
}

struct Box {
    int x0, y0, x1, y1;
};
Box around(const Drawing &d, const Image &image) {
    Point least{1e9f, 1e9f}, most{-1e9f, -1e9f};
    for (const Part &p : *d.parts)
        for (const Point &q : p.outline) {
            least = {std::min(least.x, q.x), std::min(least.y, q.y)};
            most = {std::max(most.x, q.x), std::max(most.y, q.y)};
        }
    return {std::max(int(floorf(d.x + least.x * d.wide)) - 3, 0), std::max(int(floorf(d.y + least.y * d.high)) - 3, 0),
            std::min(int(ceilf(d.x + most.x * d.wide)) + 3, image.width), std::min(int(ceilf(d.y + most.y * d.high)) + 3, image.height)};
}

/* Takes it out: what is around it goes on to where it was. */
void remove(Image &image, const Drawing &d) {
    const Box box = around(d, image);
    const int wide = box.x1 - box.x0, high = box.y1 - box.y0;
    std::vector<uint8_t> gone(wide * high);
    for (int y = 0; y < high; y++)
        for (int x = 0; x < wide; x++) {
            const float at = (box.x0 + x + 0.5f - d.x) / d.wide, down = (box.y0 + y + 0.5f - d.y) / d.high;
            for (const Part &p : *d.parts) gone[y * wide + x] |= is_inside(p.outline, at, down) || how_far(p.outline, at, down, true) < d.edge;
        }
    for (bool any = true; any;) {
        any = false;
        const std::vector<uint8_t> before = gone;
        for (int y = 0; y < high; y++)
            for (int x = 0; x < wide; x++) {
                if (!before[y * wide + x]) continue;
                for (int k = 0; k < 4; k++) {
                    const int u = x + (k == 0) - (k == 1), v = y + (k == 2) - (k == 3);
                    if (u < 0 || v < 0 || u >= wide || v >= high || before[v * wide + u]) continue;
                    image.pixels[(box.y0 + y) * image.width + box.x0 + x] = image.at(box.x0 + u, box.y0 + v);
                    gone[y * wide + x] = 0;
                    any = true;
                    break;
                }
            }
    }
}

void draw(std::vector<uint32_t> &out, const Image &image, int size, const Drawing &d) {
    constexpr int TIMES = 3;
    const Box box = around(d, image);
    const int wide = image.width * size;
    for (const Part &p : *d.parts) {
        std::vector<std::vector<Point>> all;
        for (const Stroke &s : p.strokes) all.push_back(s.round ? bend(s.points, !s.wide) : s.points);
        for (int y = box.y0 * size; y < box.y1 * size; y++)
            for (int x = box.x0 * size; x < box.x1 * size; x++) {
                uint32_t &to = out[y * wide + x];
                const float cx = ((x + 0.5f) / size - d.x) / d.wide, cy = ((y + 0.5f) / size - d.y) / d.high;
                const float far = how_far(p.outline, cx, cy, true);
                const bool within = is_inside(p.outline, cx, cy), close = far < p.line + 1;
                if (!within && far > 1) continue;
                int sum[4] = {};
                for (int t = 0; t < TIMES * TIMES; t++) {
                    const float ax = ((x + (t % TIMES + 0.5f) / TIMES) / size - d.x) / d.wide;
                    const float ay = ((y + (t / TIMES + 0.5f) / TIMES) / size - d.y) / d.high;
                    uint32_t color = to;
                    if (close ? is_inside(p.outline, ax, ay) : within) {
                        color = p.color;
                        if (!close || how_far(p.outline, ax, ay, true) > p.line)
                            for (size_t i = 0; i < all.size(); i++) {
                                const Stroke &s = p.strokes[i];
                                if (s.wide ? how_far(all[i], ax, ay, false) < s.wide / 2 : is_inside(all[i], ax, ay)) color = s.color;
                            }
                    }
                    for (int k = 0; k < 4; k++) sum[k] += k < 3 ? part(color, k) * part(color, 3) / 255 : part(color, 3);
                }
                uint32_t c = 0;
                for (int k = 0; k < 4; k++) c |= uint32_t(sum[k] / (TIMES * TIMES)) << (k * 8);
                to = c;
            }
    }
}
}

namespace {
/* Calls it for each number below count. What is as large as a layer is worth several cores. */
template <typename Work> void for_each(int count, bool large, const Work &work) {
    constexpr int THREADS = 3;
    std::atomic<int> next{0};
    auto run = [&] {
        for (int i; (i = next++) < count;) work(i);
    };
    std::vector<std::thread> more;
    for (int i = 1; large && i < THREADS; i++) more.emplace_back(run);
    run();
    for (std::thread &one : more) one.join();
}
}

std::vector<uint32_t> enlarge(const uint32_t *pixels, int width, int height, int size) {
    const bool large = width * height >= 200 * 200;
    Image image{std::vector<uint32_t>(pixels, pixels + width * height), width, height};
    for (uint32_t &p : image.pixels)
        if (!(p >> 24)) p = 0;
    std::vector<Drawing> drawings;
    if (int x, y; find_pen(image, x, y)) drawings.push_back({&pen_parts(), float(x), float(y), 1, 1, 1.6f});
    find_bags(image, drawings);
    for (const Drawing &d : drawings) remove(image, d);
    const std::vector<Figure> figures = find_figures(image);
    for (const Figure &f : figures) {
        for (int i = 0; i < 15; i++)
            if (uint32_t &p = image.pixels[(f.y + i / 3) * width + f.x + i % 3]; p == f.color) p = f.paper;
        if (f.sure) image.pixels[(f.y + 1) * width + f.x - 1] = f.paper;
    }
    mix_dither(image);
    clean_slots(image);
    clean_clock(image);
    const Land land = find_land(image);
    Image original = image;
    for (uint32_t &p : original.pixels)
        if (p >> 24 < 255) p = 0;
    std::vector<float> details = find_details(original);
    std::vector<int16_t> owner;
    const std::vector<Round> rounds = find_round(original, owner, details);
    if (!rounds.empty()) {
        std::vector<int16_t> same = owner;
        widen(original, same);
        for (int i = 0; i < width * height; i++)
            if (same[i] >= 0 && details[i] < 1)
                for (int k = 0; k < 4; k++) {
                    const int n = i + (k == 0) - (k == 1) + ((k == 2) - (k == 3)) * width;
                    if (n >= 0 && n < width * height && owner[n] >= 0 && details[n] >= 1) details[i] = 1;
                }
    }
    const Soft soft(original, size);
    std::optional<Fine> fine; /* only for what needs it */
    for (int i = 0; i < width * height && !fine; i++)
        if (details[i] > 0 && (owner[i] < 0 || !rounds[owner[i]].bands)) fine.emplace(original);
    sharpen(image);
    sweep(image);
    for (uint32_t &p : image.pixels)
        if (p >> 24 < 255) p = 0;
    if (!rounds.empty()) {
        clean_edge(image, owner, rounds, details);
        widen(image, owner);
    }
    Tracer tracer(image);
    tracer.run();
    for_each(tracer.paths.size(), large, [&](int i) {
        smooth_land(tracer.paths[i], land);
        smooth(tracer.paths[i], land);
    });
    tracer.join();

    /* Drawn in rows, each a few times: between two borders, there is one color. */
    constexpr int TIMES = 4;
    const int rows = height * size * TIMES, columns = width * size;
    std::vector<std::vector<Crossing>> crossings(rows);
    for (const Path &path : tracer.paths) {
        const std::vector<Point> &l = path.line;
        const int sides = path.points.size();
        for (size_t i = 0; i + 1 < l.size(); i++) {
            const int side = int(path.where[i]) % sides;
            const uint32_t before = path.before[side], behind = path.behind[side];
            const float scale = size * TIMES, y0 = l[i].y * scale - 0.5f, y1 = l[i + 1].y * scale - 0.5f;
            const bool down = y1 > y0;
            const int first = std::max(int(ceilf(std::min(y0, y1))), 0), last = std::min(int(ceilf(std::max(y0, y1))), rows);
            for (int row = first; row < last; row++) {
                const float x = (l[i].x + (l[i + 1].x - l[i].x) * (row - y0) / (y1 - y0)) * size;
                crossings[row].push_back({x, down ? behind : before, down ? before : behind});
            }
        }
    }
    for_each(rows, false, [&](int row) {
        auto &list = crossings[row];
        std::sort(list.begin(), list.end(), [](const Crossing &a, const Crossing &b) { return a.x < b.x; });
        /* The two borders of something very thin may have changed places: the colors tell which one is first. */
        uint32_t color = 0;
        for (size_t i = 0; i < list.size(); color = list[i++].behind) {
            if (list[i].before == color) continue;
            constexpr size_t FAR = 4;
            for (size_t k = i + 1; k < std::min(i + FAR, list.size()) && list[k].x - list[i].x < size * 1.5f; k++) {
                if (list[k].before != color) continue;
                const float x = list[i].x;
                std::rotate(list.begin() + i, list.begin() + k, list.begin() + k + 1);
                list[i].x = x;
                break;
            }
        }
    });
    /* The color at a place in a row, if the borders on both sides of it say the same. It is empty before the first one
     * and behind the last one. */
    auto look = [&](int row, float x, uint32_t &color) {
        const auto &list = crossings[row];
        size_t i = 0;
        while (i < list.size() && list[i].x <= x) i++;
        color = i ? list[i - 1].behind : 0;
        return color == (i < list.size() ? list[i].before : 0);
    };
    std::vector<uint32_t> out(columns * height * size);
    for_each(height, large, [&](int line) {
    /* Where there is no border within a pixel nor beside it, all of it has one color. */
    std::vector<uint8_t> busy(width);
    for (int x = 0; x < width; x++) {
        const uint32_t own = image.pixels[line * width + x];
        busy[x] = details[line * width + x] > 0 || owner[line * width + x] >= 0;
        for (int v = std::max(line - 1, 0); v <= std::min(line + 1, height - 1); v++)
            for (int u = std::max(x - 1, 0); u <= std::min(x + 1, width - 1); u++) busy[x] |= image.pixels[v * width + u] != own;
    }
    for (int row = line * size * TIMES; row < (line + 1) * size * TIMES; row++) {
        const auto &list = crossings[row];
        for (size_t i = 0; i < list.size(); i++) {
            const bool last = i + 1 == list.size(), sure = list[i].behind == (last ? 0 : list[i + 1].before);
            const int from = std::clamp(int(list[i].x / size), 0, width - 1);
            const int to = sure ? from : last ? width - 1 : std::clamp(int(list[i + 1].x / size), 0, width - 1);
            for (int x = from; x <= to; x++) busy[x] = 1;
        }
    }
    std::vector<float> sum((columns + 1) * 4);
    for (int y = line * size; y < (line + 1) * size; y++) {
        std::fill(sum.begin(), sum.end(), 0.f);
        for (int t = 0; t < TIMES; t++) {
            auto &list = crossings[y * TIMES + t];
            for (size_t i = 0; i < list.size(); i++) {
                const bool last = i + 1 == list.size();
                const bool sure = list[i].behind == (last ? 0 : list[i + 1].before);
                uint32_t c = list[i].behind;
                int checked = -1;
                const float x0 = std::clamp(list[i].x, 0.f, float(columns));
                const float x1 = last ? columns : std::clamp(list[i + 1].x, 0.f, float(columns));
                for (int x = int(x0); x < columns && x < x1; x++) {
                    if (!busy[x / size]) {
                        x = (x / size + 1) * size - 1;
                        continue;
                    }
                    /* Where borders meet, one may end a bit above or below the other: the rows beside it know better. */
                    bool known = sure;
                    if (!sure) {
                        const int row = y * TIMES + t;
                        for (int k = 1; k <= TIMES * size / 2 && !known; k++)
                            known = (row >= k && look(row - k, x + 0.5f, c)) || (row + k < rows && look(row + k, x + 0.5f, c));
                    }
                    /* Lines that crossed each other: as it was before, except close to them. */
                    if (!known) {
                        const bool near0 = x - x0 < size * 0.7f, near1 = x1 - x < size * 0.7f;
                        c = near0 && (!near1 || x - x0 < x1 - x) ? list[i].behind
                            : near1                              ? last ? 0 : list[i + 1].before
                                                                 : image.pixels[y / size * width + x / size];
                    } else if (!sure) {
                    } else if (const int here = x / size; here != checked) {
                        /* Nothing gets further than to the next pixel. */
                        checked = here;
                        c = list[i].behind;
                        bool found = false;
                        const int row = y / size;
                        for (int v = std::max(row - 1, 0); v <= std::min(row + 1, height - 1) && !found; v++)
                            for (int u = std::max(here - 1, 0); u <= std::min(here + 1, width - 1) && !found; u++)
                                found = image.pixels[v * width + u] == c;
                        if (!found) c = image.pixels[row * width + here];
                    }
                    if (!(c >> 24)) continue;
                    const float part_ = std::min(x1, x + 1.f) - std::max(x0, float(x));
                    const float a = part_ * part(c, 3) / 255.f;
                    for (int k = 0; k < 3; k++) sum[x * 4 + k] += a * part(c, k);
                    sum[x * 4 + 3] += part_ * part(c, 3);
                }
            }
        }
        for (int x = 0; x < columns; x++) {
            uint32_t p = 0;
            if (!busy[x / size]) {
                p = image.pixels[line * width + x / size];
                out[y * columns + x] = p >> 24 ? p : 0;
                continue;
            }
            if (const float much = details[y / size * width + x / size]; much > 0) {
                float other[4];
                const int one = owner[y / size * width + x / size];
                if (one < 0 || !rounds[one].bands || !follow_edge(soft, rounds[one], x, y, size, other)) {
                    if (fine) fine->at(x, y, size, other);
                    else soft.at(x, y, other);
                }
                for (int k = 0; k < 4; k++) sum[x * 4 + k] += (other[k] * TIMES - sum[x * 4 + k]) * much;
            }
            if (const int own = owner[y / size * width + x / size]; own >= 0) {
                const float cover = rounds[own].cover((x + 0.5f) / size, (y + 0.5f) / size, 1.f / size);
                for (int k = 0; k < 4; k++) sum[x * 4 + k] *= cover;
            }
            for (int k = 0; k < 4; k++) p |= uint32_t(std::clamp(int(sum[x * 4 + k] / TIMES + 0.5f), 0, 255)) << (k * 8);
            out[y * columns + x] = p;
        }
    }
    });
    for (const Drawing &d : drawings) draw(out, image, size, d);
    for (const Figure &f : figures) draw(out, image, size, f);
    return out;
}
}
