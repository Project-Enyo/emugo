#include "screens.h"

#include <EGL/egl.h>
#include <math.h>
#include <stdio.h>

#include <algorithm>
#include <chrono>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#include "icons.h"
#include "letters.h"
#include "menus.h"
#include "shapes.h"
#include "signs.h"
#include "typing.h"

// After melonDS, whose types it does not share.
#include "SDL.h"
#include "port.h"
#ifdef __ANDROID__
#include <android/native_window_jni.h>
#include <jni.h>
#endif

namespace screens {
namespace {
constexpr float SHAPE = float(WIDTH) / HEIGHT;

/* DUAL: each on a display of its own. Without a second display it looks like WIDE.
 * WIDE: the lower screen alone, the 3D world wider than on the DS. */
enum Layout { DUAL, BIG_SMALL, SIDE_BY_SIDE, WIDE, LAYOUTS };
enum { UPPER, LOWER };

struct Rect {
    float x = 0, y = 0, w = 0, h = 0;
    bool has(float px, float py) const { return w > 0 && px >= x && px < x + w && py >= y && py < y + h; }
};

/* The lock is for what the app's thread and the game's thread share. */
std::mutex lock;
Rect places[2];           /* on the main display, as wide as they are drawn */
Rect second_places[2];    /* on the second one */
Rect second_world;        /* the world there, which fills it; what is on it has its place in second_places */
Rect second_button;       /* the one for the menu there */
bool on_world;            /* the stylus is on the world, not on something in front of it */
bool wide[2];             /* on the main display: with the columns beside the DS's own picture */
int columns;              /* how many those are on each side */
int active_finger = -1;   /* the finger that is the stylus */
bool on_second;
Point finger_at;
bool finger_down;
/* The game overlooks a tap that is only there for a frame or two. */
constexpr int TAP_FRAMES = 4;
int finger_seen;
/* Nor does it take a design along, or put it down, if the stylus does not rest before and after. */
constexpr int REST_FRAMES = 6, DROP_FRAMES = 8;
int finger_least = TAP_FRAMES;
int finger_rests; /* so much longer it stays here: */
Point finger_first;
bool finger_lifted;
/* On a keyboard the next finger is often there before the last one is gone, and the game overlooks keys that follow each
 * other faster than this: they wait for their turn. */
constexpr int KEY_FRAMES = 5;
bool keyboard;
std::vector<Point> keys_waiting;
bool key_held; /* the last of them still is */
int finger_away; /* so much longer nothing is touched */
bool menu;             /* the one with one's things is there */
bool designs;          /* and shows them */
bool on_design;        /* and the finger took one of them */
bool on_pattern;       /* it is on what is behind the menu, which goes on beside the DS's screen */
/* Since when a finger has been on that, in pictures of the game, or -1. */
constexpr int HOLD_FRAMES = 45;
int pattern_frames = -1;

int world = -1;       /* the screen with the 3D world, or -1 until there is one */
int alone = -1;       /* the screen that has all the display, as the other one is black */
bool started, merged; /* merged: both in one picture, the logos at the start */
Shown before{-1, true, true};
int layout = DUAL;
std::string settings;
Pictures pictures;
Rect button_place; /* the one for the menu, on the main display */
bool on_button;    /* the stylus is on what it stands for */
bool save_wanted, feather_finger; /* that one is on it */
/* The feather is to the left of it, this far. Fingers need some room around both. */
constexpr float FEATHER = 26, ROOM = 8, BETWEEN = 1;
constexpr float SIGNAL_EDGE = 3; /* so far the sign for the connection is from the picture's edges */
GLuint circle_program;
GLint circle_place_at, circle_at;
GLuint taxi_program;
GLint taxi_place_at, taxi_time_at, taxi_light_at, taxi_dot_at;
/* A door that opens is not loading yet. */
constexpr int TAXI_WAITS = 20;
constexpr float TAXI_AWAY = 60; /* from the edges of a picture of 1920 x 1080 */
constexpr float TAXI_WIDTH = 2.16f; /* from one bumper to the other, in the units of its program */
constexpr float TAXI_COMES = 1 / 12.f, TAXI_GOES = 1 / 5.f;
int taxi_age, black_for;
bool welcoming, welcomed; /* the first screen, with the copyright, has been there */
float taxi_light;
GLuint program, art_program, smooth_program, vertex_array;
GLint art_place_at, art_box_at, art_age_at, art_light_at, smooth_place_at, smooth_box_at, smooth_columns_at, smooth_light_at;
/* A picture of the app's own, from the app's thread before the game starts. */
struct Picture {
    std::vector<unsigned char> pixels;
    int width, height;
    float w, h; /* in pixels of the DS */
    GLuint texture;
} arts[ARTS];
Title title;
/* The letters of the game's font in cells of CELL x CELL of the DS's pixels, 16 in a row. */
constexpr int CELL = 24, CELL_BORDER = 3;
int font_rows;
std::vector<unsigned char> font_pixels;
int font_width, font_height;
GLuint font_texture, letter_program, letter_buffer, letter_array;
/* What assets/ui looks like, all in one picture, and where each of them is in it. */
std::vector<unsigned char> shape_pixels;
int shape_width, shape_height;
Rect shape_cells[shapes::KINDS];
GLuint shape_texture, shape_program, shape_buffer, shape_array;
Text text;
bool upper_visible;
bool unseen; /* what is drawn is not for the player */
bool covered[2];
/* On a single display the game stays there while a menu is open: the menu has the left half and the world the right one,
 * each filling its own. How far that has come, from 0 to 1, and where one ends and the other begins. */
constexpr float SPLIT_STEP = 1 / 14.f;
float split;
int shown_width;
Rect limits[2];
std::atomic<bool> low_battery;
/* The display that is drawn now is the second one. */
bool drawing_second;
/* The menus' pattern looks the same so many rows further on. */
constexpr int PATTERN = 64;
GLuint sky_program;
GLint sky_place_at, sky_light_at;
GLint place_at, layer_at, part_at, size_at, scale_at;
Rect shown; /* what the app knows of the picture's place */
int told_layout = -1;

#ifdef __ANDROID__
JavaVM *vm;
jclass activity;
std::atomic<bool> has_second;
/* Guarded by second_lock, also while something is drawn there: once the app's thread has taken the
 * window back, nothing draws on it any more. */
std::mutex second_lock;
ANativeWindow *second_window;
int second_width, second_height;
bool second_changed;
EGLSurface second_surface = EGL_NO_SURFACE; /* the game's thread only */

JNIEnv *env() {
    JNIEnv *out = nullptr;
    vm->AttachCurrentThread(&out, nullptr);
    return out;
}
#endif

const char *VERTEX = R"(#version 300 es
uniform vec4 place; // left, top, right, bottom, from -1 to 1
out highp vec2 at;
void main() {
    vec2 corner = vec2(gl_VertexID & 1, gl_VertexID >> 1);
    at = corner;
    gl_Position = vec4(mix(place.xy, place.zw, corner), 0.0, 1.0);
}
)";
/* Black, except for what is within a circle. */
const char *CIRCLE = R"(#version 300 es
precision highp float;
uniform vec3 circle; // its middle, from the lower left corner of the display, and its radius
out vec4 color;
void main() {
    color = vec4(0.0, 0.0, 0.0, clamp(distance(gl_FragCoord.xy, circle.xy) - circle.z + 0.5, 0.0, 1.0));
}
)";
/* The game's taxi, which drives on the spot in the lower right corner while there is nothing but black: it shakes, its
 * wheels turn, and little clouds come out behind it. */
const char *TAXI = R"(#version 300 es
precision highp float;
uniform float time, light, dot_size; // in seconds; from 0 to 1; one of the display's pixels
in vec2 at;
out vec4 color;
vec4 seen;
float Box(vec2 p, vec2 half_size, float r) {
    vec2 d = abs(p) - half_size + r;
    return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
}
float Join(float a, float b, float k) {
    float h = max(k - abs(a - b), 0.0) / k;
    return min(a, b) - h * h * k * 0.25;
}
void Paint(float d, vec3 c, float much) {
    float a = clamp(0.5 - d / dot_size, 0.0, 1.0) * much;
    seen = vec4(mix(seen.rgb, c, a), a + seen.a * (1.0 - a));
}
void Wheel(vec2 p) {
    Paint(length(p) - 0.2, vec3(0.13, 0.11, 0.12), 1.0);
    Paint(length(p) - 0.125, vec3(0.86, 0.84, 0.78), 1.0);
    float turn = -time * 11.0;
    vec2 q = mat2(cos(turn), -sin(turn), sin(turn), cos(turn)) * p;
    float spokes = min(min(Box(q, vec2(0.1, 0.014), 0.01), Box(vec2(q.x * 0.5 + q.y * 0.866, q.y * 0.5 - q.x * 0.866), vec2(0.1, 0.014), 0.01)),
                       Box(vec2(q.x * 0.5 - q.y * 0.866, q.y * 0.5 + q.x * 0.866), vec2(0.1, 0.014), 0.01));
    Paint(spokes, vec3(0.52, 0.48, 0.45), 1.0);
    Paint(length(p) - 0.04, vec3(0.42, 0.27, 0.2), 1.0);
}
void main() {
    vec2 p = vec2(mix(-2.6, 1.3, at.x), mix(1.05, -0.5, at.y));
    const vec3 BROWN = vec3(0.45, 0.25, 0.19), DEEP = vec3(0.33, 0.17, 0.14), CREAM = vec3(0.96, 0.92, 0.82);
    seen = vec4(CREAM, 0.0);
    /* the clouds, the oldest first */
    for (int i = 4; i >= 0; i--) {
        float number = floor(time * 1.5) - float(i), age = (fract(time * 1.5) + float(i)) / 5.0;
        float odd = fract(sin(number * 12.99) * 437.58);
        vec2 to = vec2(-1.08 - 1.15 * (1.0 - (1.0 - age) * (1.0 - age)), -0.2 + age * (0.25 + 0.3 * odd) + 0.025 * sin(time * 9.0 + number * 2.0));
        float r = 0.055 + 0.17 * sqrt(age) * (0.8 + 0.4 * odd);
        vec2 q = p - to;
        float d = length(q) - r;
        d = min(d, length(q - r * vec2(0.85, -0.25)) - r * 0.68);
        d = min(d, length(q + r * vec2(0.85, 0.2)) - r * 0.72);
        d = min(d, length(q - r * vec2(0.25, 0.6)) - r * 0.66);
        float fade = smoothstep(0.0, 0.06, age) * (1.0 - smoothstep(0.55, 1.0, age));
        Paint(d, CREAM, fade);
    }
    /* the road is not quite even */
    float beat = time * 6.2832;
    float jump = 0.022 * abs(sin(beat * 2.6)) + 0.012 * sin(beat * 4.1), lean = 0.016 * sin(beat * 2.6 + 0.8);
    vec2 b = p - vec2(0.0, jump);
    b = vec2(b.x + b.y * lean, b.y - b.x * lean);
    float lower = Box(b - vec2(0.0, 0.0), vec2(0.98, 0.21), 0.17);
    float hood = Box(b - vec2(0.55, 0.12), vec2(0.4, 0.17), 0.15);
    float cabin = Box(vec2(b.x + 0.22 + (b.y - 0.4) * 0.13, b.y - 0.36), vec2(0.6, 0.38), 0.3);
    float body = Join(Join(lower, hood, 0.12), cabin, 0.14);
    /* the light on the roof */
    Paint(Box(b - vec2(-0.24, 0.78), vec2(0.13, 0.085), 0.05), vec3(1.0, 0.86, 0.42), 1.0);
    Paint(Box(b - vec2(-0.24, 0.72), vec2(0.17, 0.03), 0.02), DEEP, 1.0);
    /* bumpers */
    Paint(Box(b - vec2(0.98, -0.13), vec2(0.1, 0.045), 0.04), CREAM, 1.0);
    Paint(Box(b - vec2(-0.98, -0.13), vec2(0.1, 0.045), 0.04), CREAM, 1.0);
    Paint(body, BROWN, 1.0);
    Paint(max(body, b.y + 0.06), DEEP, 1.0);
    Paint(max(abs(b.y + 0.05) - 0.014, body + 0.02), CREAM, 0.9);
    /* a gleam along the roof and the hood */
    Paint(max(abs(body + 0.055) - 0.014, 0.42 - b.y - 0.12 * step(0.35, b.x) * 2.0), vec3(0.66, 0.42, 0.33), 1.0);
    /* the windows, in one frame */
    float glass = Box(vec2(b.x + 0.22 + (b.y - 0.4) * 0.2, b.y - 0.37), vec2(0.47, 0.215), 0.17);
    Paint(glass - 0.035, CREAM, 1.0);
    vec3 blue = mix(vec3(0.42, 0.68, 0.8), vec3(0.72, 0.9, 0.95), step(0.0, sin((b.x + b.y * 0.7) * 9.0 + 0.6) - 0.55));
    Paint(glass, blue, 1.0);
    Paint(max(abs(b.x + 0.2) - 0.026, glass), CREAM, 1.0);
    /* doors and their handles */
    Paint(max(abs(b.x + 0.2) - 0.01, max(b.y - 0.12, -0.17 - b.y)), DEEP, 1.0);
    Paint(Box(b - vec2(-0.08, 0.05), vec2(0.06, 0.017), 0.015), CREAM, 1.0);
    Paint(Box(b - vec2(-0.5, 0.05), vec2(0.06, 0.017), 0.015), CREAM, 1.0);
    /* the lamps */
    Paint(length((b - vec2(0.9, 0.1)) * vec2(1.25, 1.0)) - 0.1, CREAM, 1.0);
    Paint(length((b - vec2(0.91, 0.1)) * vec2(1.25, 1.0)) - 0.068, vec3(1.0, 0.86, 0.42), 1.0);
    Paint(Box(b - vec2(-0.95, 0.06), vec2(0.03, 0.06), 0.025), vec3(0.85, 0.27, 0.2), 1.0);
    /* the wheels stay on the road, each in its arch */
    for (int i = 0; i < 2; i++) {
        vec2 hub = vec2(i == 0 ? -0.56 : 0.56, -0.24 + 0.012 * abs(sin(beat * 2.6 + float(i) * 1.7)));
        Paint(max(length(p - hub) - 0.27, -(p.y - hub.y) - 0.02), vec3(0.2, 0.1, 0.09), 1.0);
        Wheel(p - hub);
    }
    color = vec4(seen.rgb * seen.a, seen.a) * light;
}
)";
/* Pixels stay sharp, with a soft edge as wide as one pixel of the display. */
const char *SCREEN = R"(#version 300 es
precision highp float;
precision highp sampler2DArray;
uniform sampler2DArray picture;
uniform float layer;
uniform vec2 size; // of the picture
uniform vec2 part; // the first column to show and the one after the last
uniform vec2 scale; // display pixels per pixel of the picture
in vec2 at;
out vec4 color;
void main() {
    vec2 p = vec2(mix(part.x, part.y, at.x), at.y * size.y), inside = fract(p) - 0.5, still = 0.5 - 0.5 / scale;
    p = floor(p) + 0.5 + (inside - clamp(inside, -still, still)) * scale;
    p.x = clamp(p.x, part.x + 0.5, part.y - 0.5);
    color = vec4(textureLod(picture, vec3(p / size, layer), 0.0).rgb, 1.0);
}
)";
/* With a world a display's picture is made in three steps: what is behind the world, the world with its more pixels,
 * and what is in front of it. Most of the first and the last is of one color or not there at all, and smooth outlines
 * take the graphics chip of a small handheld long. So all is drawn in cells of 8 x 8 of the DS's pixels, each as it
 * needs to be. */
const char *CELLS = R"(#version 300 es
precision highp float;
precision highp int;
precision highp sampler2DArray;
uniform vec4 place;
uniform sampler2DArray cells;
uniform int layer;
uniform int wanted; // 0: of one color, 1: with outlines, 2: where the world is seen, 3 and 4: as 1, but see below
uniform vec2 part; // the first column to show and the one after the last
uniform int across; // cells in a row
out vec2 at; // in the DS's pixels
const int BEHIND = 2;
void main() {
    ivec2 cell = ivec2(gl_InstanceID % across, gl_InstanceID / across);
    int what = int(texelFetch(cells, ivec3(cell, layer), 0).r * 255.0 + 0.5);
    bool drawn = wanted == 2 ? (what & 2) != 0 : (what & 1) == wanted && (wanted == 1 || (what & 4) == 0);
    vec2 from = vec2(cell * 8), to = min(from + 8.0, vec2(4096.0, 192.0));
    from.x = clamp(from.x, part.x, part.y);
    to.x = clamp(to.x, part.x, part.y);
    at = mix(from, to, vec2(gl_VertexID & 1, gl_VertexID >> 1));
    if (wanted >= 3) {
        /* For LINES the pixels, for COMPARE what lies between them: one more in each direction. */
        float more = float(wanted - 3);
        drawn = (what & 1) != 0;
        at = vec2(cell * 8) + vec2(gl_VertexID & 1, gl_VertexID >> 1) * (8.0 + more);
        gl_Position = drawn ? vec4(at / (part + more) * 2.0 - 1.0, 0.0, 1.0) : vec4(-2.0, -2.0, 0.0, 1.0);
        return;
    }
    vec2 on = vec2((at.x - part.x) / (part.y - part.x), at.y / 192.0);
    gl_Position = drawn && to.x > from.x ? vec4(mix(place.xy, place.zw, on), 0.0, 1.0) : vec4(-2.0, -2.0, 0.0, 1.0);
}
)";
const char *PLAIN = R"(#version 300 es
precision highp float;
precision highp int;
precision highp sampler2DArray;
uniform sampler2DArray picture; // the upper screen, the lower one, and what is behind the world
uniform int from;
in vec2 at;
out vec4 color;
void main() { color = texelFetch(picture, ivec3(at, from), 0); }
)";
/* Outlines in place of steps: each of the four pixels around a place gets a score, from how many of those around look
 * like it and how near they are, and the best one is seen there. What looks like what is the same for all places
 * between four pixels, so it is found out once, in the DS's own size: 16 numbers of 2 bits for each of the four. */
const char *COMPARE = R"(#version 300 es
precision mediump float;
precision highp int;
precision mediump sampler2DArray;
uniform sampler2DArray picture;
uniform sampler2DArray lines;
uniform int from;
uniform ivec2 last;
uniform int row;
in highp vec2 at;
out uvec4 found;
vec4 Texel(ivec2 p) {
    return texelFetch(picture, ivec3(clamp(p, ivec2(0), last), from), 0);
}
void main() {
    ivec2 mid = ivec2(gl_FragCoord.xy) - 1;
    vec4 a = Texel(mid), b = Texel(mid + ivec2(1, 0)), c = Texel(mid + ivec2(0, 1)), d = Texel(mid + ivec2(1, 1));
    found = uvec4(0u);
    if (a == b && a == c && a == d) return;
    /* Only one of the four rows, for one of the four channels. All in one is ten times as slow on small handhelds,
     * as it is too much to keep at once. */
    uvec4 numbers = uvec4(0u);
    for (int x = 0; x < 4; x++) {
        ivec2 p = clamp(mid + ivec2(x, row) - 1, ivec2(0), last);
        vec4 one = Texel(p), da = one - a, db = one - b, dc = one - c, dd = one - d;
        /* 1, 2 or 3: none of it is rare, a little, very. */
        uint rare = uint(texelFetch(lines, ivec3(p, from), 0).r * 5.0 + 0.1);
        numbers |= uvec4(lessThan(vec4(dot(da, da), dot(db, db), dot(dc, dc), dot(dd, dd)), vec4(0.0114)))
            * (rare << uint(x * 2));
    }
    numbers <<= uvec4(0u, 8u, 16u, 24u);
    found = uvec4(numbers.x | numbers.y | numbers.z | numbers.w);
}
)";
const char *OUTLINES = R"(#version 300 es
precision mediump float; // twice as fast on many handhelds
precision highp int;
precision mediump sampler2DArray;
precision highp usampler2DArray;
uniform sampler2DArray picture;
uniform usampler2DArray found;
uniform int from;
uniform ivec2 last;
uniform float scale; // display pixels per pixel of the DS
in highp vec2 at;
out vec4 color;
vec4 Texel(ivec2 p) {
    return texelFetch(picture, ivec3(clamp(p, ivec2(0), last), from), 0);
}
/* The scores of all four from a row. */
vec4 Row(uint row, vec4 across) {
    uvec4 numbers = uvec4(row) >> uvec4(0u, 8u, 16u, 24u);
    return vec4(numbers & 3u) * across.x + vec4((numbers >> 2) & 3u) * across.y + vec4((numbers >> 4) & 3u) * across.z
        + vec4((numbers >> 6) & 3u) * across.w;
}
float Alike(vec4 x, vec4 y) {
    vec4 d = x - y;
    return dot(d, d) < 0.0114 ? 1.0 : 0.0;
}
vec4 Smooth(highp vec2 p) {
    highp vec2 q = p - 0.5, first = floor(q);
    vec2 f = q - first;
    ivec2 mid = ivec2(first);
    ivec3 place = ivec3(mid + 1, from);
    uvec4 numbers = texelFetch(found, place, 0);
    vec4 a = Texel(mid);
    if (numbers.y == 0u) return a;
    vec4 b = Texel(mid + ivec2(1, 0)), c = Texel(mid + ivec2(0, 1)), d = Texel(mid + ivec2(1, 1));
    vec4 dx = vec4(-1.0, 0.0, 1.0, 2.0) - f.x, dy = vec4(-1.0, 0.0, 1.0, 2.0) - f.y;
    vec4 across = exp2(-1.28 * dx * dx), down = exp2(-1.28 * dy * dy);
    vec4 score = Row(numbers.x, across) * down.x + Row(numbers.y, across) * down.y + Row(numbers.z, across) * down.z
        + Row(numbers.w, across) * down.w;
    float most = max(max(score.x, score.y), max(score.z, score.w));
    vec4 best = most == score.x ? a : most == score.y ? b : most == score.z ? c : d;
    vec4 alike = vec4(Alike(best, a), Alike(best, b), Alike(best, c), Alike(best, d));
    /* Those that are nearly the same go over into each other. */
    vec4 near = vec4((1.0 - f.x) * (1.0 - f.y), f.x * (1.0 - f.y), (1.0 - f.x) * f.y, f.x * f.y) + 0.001;
    vec4 part = near * alike;
    best = (a * part.x + b * part.y + c * part.z + d * part.w) / dot(part, vec4(1.0));
    vec4 rest = score * (1.0 - alike);
    float next = max(max(rest.x, rest.y), max(rest.z, rest.w));
    if (next <= 0.0) return best;
    vec4 second = next == rest.x ? a : next == rest.y ? b : next == rest.z ? c : d;
    return mix(second, best, clamp(0.5 + (most - next) / (most + next) * scale * 0.8, 0.5, 1.0));
}
void main() {
    color = Smooth(at);
}
)";
/* What is behind the world: the sky, as SkyStrip has made it. */
const char *CLOUDS = R"(#version 300 es
precision highp float;
precision highp int;
precision mediump sampler2DArray;
uniform sampler2DArray picture;
uniform sampler2D sky;
uniform int from;
in vec2 at;
out vec4 color;
void main() {
    vec4 behind = texelFetch(picture, ivec3(at, from), 0);
    vec3 there = textureLod(sky, at / vec2(textureSize(picture, 0).x, 64.0), 0.0).rgb;
    color = vec4(behind.rgb + there * behind.a, behind.a);
}
)";
/* The clouds have flat steps of several pixels: this blurs them, more to the sides than up and down, in the DS's own
 * size. What is much brighter, such as the moon, stays sharper. */
const char *SOFT = R"(#version 300 es
precision mediump float;
uniform sampler2D sky;
out vec4 color;
float Bright(ivec2 p) { return dot(texelFetch(sky, clamp(p, ivec2(0), textureSize(sky, 0) - 1), 0).rgb, vec3(0.3, 0.6, 0.1)); }
void main() {
    ivec2 mid = ivec2(gl_FragCoord.xy), last = textureSize(sky, 0) - 1;
    vec3 own = texelFetch(sky, mid, 0).rgb, sum = vec3(0.0);
    /* Most of it is of one color. */
    float other = 0.0;
    for (int i = 0; i < 4; i++) {
        ivec2 side = ivec2(i & 1, i >> 1) * 2 - 1;
        vec3 a = texelFetch(sky, clamp(mid + side * ivec2(3, 1), ivec2(0), last), 0).rgb - own;
        vec3 b = texelFetch(sky, clamp(mid + side * ivec2(1, 2), ivec2(0), last), 0).rgb - own;
        other = max(other, max(dot(a, a), dot(b, b)));
    }
    if (other < 0.0002) {
        color = vec4(own, 1.0);
        return;
    }
    float all = 0.0;
    for (int y = -2; y <= 2; y++)
        for (int x = -4; x <= 4; x++) {
            vec3 one = texelFetch(sky, clamp(mid + ivec2(x, y), ivec2(0), last), 0).rgb, d = one - own;
            float part = exp2(-(dot(d, d) > 0.5 ? 0.6 : 0.13) * float(x * x) - 0.5 * float(y * y));
            sum += one * part;
            all += part;
        }
    /* The points of the stars are a pixel wide. */
    float around = min(max(Bright(mid - ivec2(1, 0)), Bright(mid + ivec2(1, 0))),
                       max(Bright(mid - ivec2(0, 1)), Bright(mid + ivec2(0, 1))));
    color = vec4(mix(sum / all, own, smoothstep(0.03, 0.08, Bright(mid) - around)), 1.0);
}
)";
/* The world has the sky in its topmost rows only. This is their picture, in the display's pixels: the colors of the lower
 * half of the game's sky, on them its clouds and stars in their own size, and the moon, which would be above it. */
const char *STRIP_ROWS = R"(#version 300 es
precision highp float;
precision highp int;
uniform sampler2D plain; // without the moon and the fireworks
out vec2 at;
out vec3 base; // the sky's color there without what is on it
out vec3 there; // and where the clouds and stars come from
const int FROM = 62;
vec3 Plain(float row) {
    ivec2 size = textureSize(plain, 0);
    vec3 sum = vec3(0.0);
    for (int i = -2; i <= 2; i++) {
        vec3 low = vec3(1.0);
        for (int k = 0; k < 8; k++) low = min(low, texelFetch(plain, ivec2((k * 43 + 11) % size.x, clamp(int(row) + i * 3, 0, size.y - 1)), 0).rgb);
        sum += low;
    }
    return sum / 5.0;
}
void main() {
    float row = float(gl_VertexID >> 1) * 2.0;
    at = vec2(float(gl_VertexID & 1) * float(textureSize(plain, 0).x), row);
    base = Plain(192.0 - (56.0 - row) * 2.2);
    there = Plain(row + float(FROM));
    gl_Position = vec4(float(gl_VertexID & 1) * 2.0 - 1.0, row / 32.0 - 1.0, 0.0, 1.0);
}
)";
const char *STRIP = R"(#version 300 es
precision highp float;
precision highp int;
uniform sampler2D sky; // softened
uniform sampler2D whole;
uniform sampler2D plain;
uniform vec4 lights; // from where to where there are fireworks
uniform vec3 moon; // where it is there, and whether
uniform bool bare; // only the colors
uniform float scale;
in vec2 at;
in vec3 base;
in vec3 there;
out vec4 color;
const float FROM = 62.0, MOON = 0.8;
vec4 Texel(ivec2 p) { return texelFetch(whole, clamp(p, ivec2(0), textureSize(whole, 0) - 1), 0); }
float Rare(ivec2 p) { return 1.0; }
SMOOTH_SOURCE
vec3 Soft(sampler2D sky, vec2 p) {
    vec2 size = vec2(textureSize(sky, 0)), q = p - 0.5, first = floor(q), f = q - first, g = 1.0 - f;
    vec2 w0 = g * g * g / 6.0, w3 = f * f * f / 6.0, w1 = 2.0 / 3.0 - 0.5 * f * f * (2.0 - f), w2 = 1.0 - w0 - w1 - w3;
    vec2 low = w0 + w1, high = w2 + w3;
    vec4 at4 = vec4(first - 0.5 + w1 / low, first + 1.5 + w3 / high) / size.xyxy;
    return (textureLod(sky, at4.xy, 0.0).rgb * low.x + textureLod(sky, at4.zy, 0.0).rgb * high.x) * low.y
        + (textureLod(sky, at4.xw, 0.0).rgb * low.x + textureLod(sky, at4.zw, 0.0).rgb * high.x) * high.y;
}
void main() {
    if (bare) {
        color = vec4(base, 1.0);
        return;
    }
    vec2 from = vec2(at.x, at.y + FROM);
    vec3 more = Soft(sky, from) - there;
    if (moon.z > 0.0) more *= smoothstep(17.0, 24.0, length(from - moon.xy));
    vec3 sum = base + more * (1.0 - 0.7 * smoothstep(20.0, 42.0, at.y));
    if (moon.z > 0.0) {
        /* It rises and sets a little here, too. */
        vec2 away = (at - vec2(moon.x, 15.0 + (moon.y - 44.0) * 0.35)) / MOON;
        float far = length(away);
        sum += vec3(0.30, 0.29, 0.22) * exp2(-max(far - 12.0, 0.0) / 7.0);
        if (far < 16.0) {
            vec3 own = Smooth(moon.xy + away, scale * MOON).rgb;
            /* The part that is in the dark lets the sky through. */
            own = mix(sum, own, 0.2 + 0.8 * smoothstep(0.4, 0.75, dot(own, vec3(0.3, 0.6, 0.1))));
            sum = mix(sum, own, clamp((14.7 - far) * scale * MOON + 0.5, 0.0, 1.0));
        }
    }
    /* They burst far down in the game's sky: here they are above the trees, and they light it up a little. */
    vec2 on = vec2(at.x, at.y + 104.0);
    if (all(greaterThan(on, lights.xy - 3.0)) && all(lessThan(on, lights.zw + 3.0))) {
        ivec2 mid = ivec2(floor(on - 0.5)), last = textureSize(whole, 0) - 1;
        vec3 core = vec3(0.0), glow = vec3(0.0);
        for (int y = -2; y <= 3; y++)
            for (int x = -2; x <= 3; x++) {
                ivec2 p = clamp(mid + ivec2(x, y), ivec2(0), last);
                vec3 more = max(texelFetch(whole, p, 0).rgb - texelFetch(plain, p, 0).rgb, 0.0);
                vec2 away = vec2(p) + 0.5 - on;
                float far = dot(away, away);
                core += more * exp2(-far * 1.3);
                glow += more * exp2(-far * 0.4);
            }
        sum += core * core * 0.35 + core * 0.15 + glow * 0.07;
    }
    color = vec4(sum, 1.0);
}
)";
/* The upper screen, where it shows nothing else. */
const char *SKY = R"(#version 300 es
precision highp float;
uniform sampler2D sky;
uniform vec2 light;
in vec2 at;
out vec4 color;
void main() {
    vec2 size = vec2(textureSize(sky, 0)), q = at * size - 0.5, first = floor(q), f = q - first, g = 1.0 - f;
    vec2 w0 = g * g * g / 6.0, w3 = f * f * f / 6.0, w1 = 2.0 / 3.0 - 0.5 * f * f * (2.0 - f), w2 = 1.0 - w0 - w1 - w3;
    vec2 low = w0 + w1, high = w2 + w3;
    vec4 at4 = vec4(first - 0.5 + w1 / low, first + 1.5 + w3 / high) / size.xyxy;
    vec3 sum = (textureLod(sky, at4.xy, 0.0).rgb * low.x + textureLod(sky, at4.zy, 0.0).rgb * high.x) * low.y
        + (textureLod(sky, at4.xw, 0.0).rgb * low.x + textureLod(sky, at4.zw, 0.0).rgb * high.x) * high.y;
    color = vec4(sum * light.x + light.y, 1.0);
}
)";
const char *WORLD = R"(#version 300 es
precision highp float;
uniform sampler2D world;
uniform vec2 whole; // its size in the DS's pixels
in vec2 at;
out vec4 color;
/* Catmull and Rom's filter in five looks at the texture: sharper than its own. */
uniform bool simple; // it has nearly as many pixels as the display
void main() {
    if (simple) {
        color = textureLod(world, at / whole, 0.0);
        return;
    }
    vec2 size = vec2(textureSize(world, 0)), q = at / whole * size, mid = floor(q - 0.5) + 0.5, f = q - mid;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f)), w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f)), w3 = f * f * (-0.5 + 0.5 * f), w12 = w1 + w2;
    vec2 p0 = (mid - 1.0) / size, p3 = (mid + 2.0) / size, p12 = (mid + w2 / w12) / size;
    vec3 a = vec3(w12.x * w0.y, w0.x * w12.y, w12.x * w12.y);
    vec2 b = vec2(w3.x * w12.y, w12.x * w3.y);
    vec4 sum = textureLod(world, vec2(p12.x, p0.y), 0.0) * a.x + textureLod(world, vec2(p0.x, p12.y), 0.0) * a.y
        + textureLod(world, p12, 0.0) * a.z + textureLod(world, vec2(p3.x, p12.y), 0.0) * b.x
        + textureLod(world, vec2(p12.x, p3.y), 0.0) * b.y;
    color = clamp(sum / (a.x + a.y + a.z + b.x + b.y), 0.0, 1.0);
}
)";
/* The shadows of all who walk, over the world. In between two pictures of it they go along. */
const char *SHADE_CORNERS = R"(#version 300 es
precision highp float;
uniform vec4 place; // of the box on the display
uniform vec4 box; // in parts of the world's picture
out vec2 at;
void main() {
    vec2 corner = vec2(gl_VertexID & 1, gl_VertexID >> 1);
    at = mix(box.xy, box.zw, corner);
    gl_Position = vec4(mix(place.xy, place.zw, corner), 0.0, 1.0);
}
)";
const char *SHADE = R"(#version 300 es
precision highp float;
uniform sampler2D dark; // and the way of each part, and what is not to be shaded: 1 who moves, 2 the crown of a tree
uniform sampler2D field; // the ways of who moves, and of what is before them
uniform sampler2D mask; // where they are
uniform sampler2D body; // the outlines of who walks, as fine as the picture
uniform vec4 bounds; // of dark, in parts of the picture
uniform vec3 shade;
uniform float left;
in vec2 at;
out vec4 color;
void main() {
    vec2 size = bounds.zw - bounds.xy;
    vec4 own = textureLod(dark, (at - bounds.xy) / size, 0.0);
    float much = own.r, them = clamp(own.a - 1.0, 0.0, 1.0);
    vec2 theirs = at;
    if (left > 0.0) {
        vec2 from = (at - own.gb * left - bounds.xy) / size;
        much = all(lessThan(abs(from - 0.5), vec2(0.5))) ? textureLod(dark, from, 0.0).r : 0.0;
        ivec2 near = ivec2(at * vec2(textureSize(field, 0)));
        vec2 there = at - texelFetch(field, near, 0).rg * left;
        if (texelFetch(mask, near, 0).r > 0.1) theirs = there;
        if (texelFetch(mask, near, 0).g > 0.1) {
            vec2 crown = (at - texelFetch(field, near, 0).ba * left - bounds.xy) / size;
            if (all(lessThan(abs(crown - 0.5), vec2(0.5)))) them = max(them, textureLod(dark, crown, 0.0).a - 1.0);
        }
    }
    // Not on themselves.
    them = max(them, textureLod(body, theirs, 0.0).r);
    much *= 1.0 - smoothstep(0.2, 0.8, them);
    color = vec4(mix(vec3(1.0), shade, much), 1.0);
}
)";
/* What the cells have: 1 more than one color, 2 the world is seen through it, 4 nothing. */
const char *LOOK = R"(#version 300 es
precision highp float;
precision highp int;
precision highp sampler2DArray;
uniform sampler2DArray picture;
in vec2 at;
/* Between four pixels, each has another weight: only if all are the same it is that color. */
const vec2 BETWEEN = vec2(0.93, 0.87);
bool Same(vec4 a, vec4 b) { return all(lessThan(abs(a - b), vec4(0.0015))); }
layout(location = 0) out float cell0;
layout(location = 1) out float cell1;
layout(location = 2) out float cell2;
int Look(int layer) {
    ivec2 last = textureSize(picture, 0).xy - 1, first = ivec2(gl_FragCoord.xy) * 8 - 2;
    vec2 unit = 1.0 / vec2(last + 1);
    vec4 one = texelFetch(picture, ivec3(clamp(first, ivec2(0), last), layer), 0);
    int out_ = one == vec4(0.0, 0.0, 0.0, 1.0) ? 4 : 0;
    for (int y = 0; y < 12; y += 2) {
        for (int x = 0; x < 12; x += 2) {
            vec4 other = textureLod(picture, vec3((vec2(first + ivec2(x, y)) + BETWEEN) * unit, layer), 0.0);
            if (!Same(other, one)) out_ |= 1;
            if (other.a > 0.0) out_ |= 2;
        }
    }
    return (out_ & 1) != 0 ? out_ & 3 : out_;
}
void main() {
    int top = Look(0), low = Look(1), behind = Look(2);
    if ((behind & 2) != 0) behind = 3; // the sky
    cell0 = float(top) / 255.0;
    cell1 = float(low) / 255.0;
    cell2 = float(behind) / 255.0;
}
)";
/* How few of the pixels around each have its color: thin lines, which are to stay. */
const char *LINES = R"(#version 300 es
precision mediump float;
precision highp int;
precision mediump sampler2DArray;
uniform sampler2DArray picture;
uniform int from;
uniform ivec2 last;
in highp vec2 at;
out float line;
const float RARE[9] = float[9](0.65, 0.6, 0.5, 0.375, 0.3, 0.275, 0.25, 0.25, 0.25);
vec4 Texel(ivec2 p) {
    return texelFetch(picture, ivec3(clamp(p, ivec2(0), last), from), 0);
}
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    vec4 own = Texel(p);
    int same = -1;
    for (int y = -1; y < 2; y++)
        for (int x = -1; x < 2; x++) same += int(Texel(p + ivec2(x, y)) == own);
    line = RARE[same];
}
)";
/* The game brings its logo in 8x8 cells, one after the other from the top left to the bottom right. In
 * each a triangle grows out of the bottom right corner. The times are the game's, in its pictures. */
const char *PICTURE = R"(#version 300 es
precision highp float;
uniform sampler2D logo;
uniform sampler2D own;
uniform vec4 box; // its place on the DS's screen
uniform float age; // of the logo, or -1 for what does not come and go with it
uniform float light;
in vec2 at;
out vec4 color;
void main() {
    vec2 p = mix(box.xy, box.zw, at), cell = floor(p / 8.0), f = p - cell * 8.0;
    float soft = length(vec2(dFdx(p.x), dFdy(p.y)));
    float since = age - (3.0 * (cell.x + cell.y) - 23.0);
    float there = age < 0.0 ? 1.0 : since < 0.0 ? 0.0 : since > 42.0 ? 1.0
        : clamp((since / 2.8 + 1.0 - (16.0 - f.x - f.y)) / soft + 0.5, 0.0, 1.0);
    // It leaves in dots, the same in each cell: one that is all wood shows them.
    if (age > 95.0 && texelFetch(own, ivec2(80, 96) + ivec2(f), 0).a < 0.5) there = 0.0;
    color = texture(logo, at) * there * light;
}
)";
/* The maker's logo is in the game only: its few pixels as one shape with a smooth edge. */
const char *SMOOTH = R"(#version 300 es
precision highp float;
precision highp sampler2DArray;
uniform sampler2DArray picture;
uniform vec4 box;
uniform float columns;
uniform float light;
in vec2 at;
out vec4 color;
vec4 weights(float x) {
    // Mitchell's filter
    vec4 d = vec4(1.0 + x, x, 1.0 - x, 2.0 - x);
    vec4 near = (7.0 * d * d * d - 12.0 * d * d + 16.0 / 3.0) / 6.0;
    vec4 far = (-7.0 / 3.0 * d * d * d + 12.0 * d * d - 20.0 * d + 32.0 / 3.0) / 6.0;
    return vec4(far.x, near.y, near.z, far.w);
}
void main() {
    vec2 p = mix(box.xy, box.zw, at) - 0.5, first = floor(p), size = vec2(256.0 + columns * 2.0, 192.0);
    vec4 x = weights(p.x - first.x), y = weights(p.y - first.y);
    float sum = 0.0;
    for (int j = 0; j < 4; j++)
        for (int i = 0; i < 4; i++)
            sum += x[i] * y[j] * textureLod(picture, vec3((first + vec2(i, j) - 0.5 + vec2(columns, 0.0)) / size, 0.0), 0.0).r;
    float shape = sum / (0.97 * light), soft = fwidth(shape) * 0.7;
    color = vec4(vec3(0.97, 0.16, 0.0) * light * smoothstep(0.5 - soft, 0.5 + soft, shape), 1.0);
}
)";

const char *LETTER_VERTEX = R"(#version 300 es
layout(location = 0) in vec2 place;
layout(location = 1) in vec2 cell;
layout(location = 2) in vec3 pixel;
layout(location = 3) in vec4 ends;
out highp vec2 at;
out highp vec3 from;
flat out highp vec4 own;
void main() {
    at = cell;
    from = pixel;
    own = ends;
    gl_Position = vec4(place, 0.0, 1.0);
}
)";
const char *LETTER = R"(#version 300 es
precision highp float;
precision highp sampler2DArray;
uniform sampler2D font;
uniform sampler2DArray colors;
in vec2 at;
in vec3 from;
flat in vec4 own; // the columns of the game's letter: beside them there may be one of another color; its layer; how much of it is there
out vec4 color;
void main() {
    /* The box of what is selected: its color is that of the place in own. */
    if (own.w < 0.0) {
        if ((int(texelFetch(colors, ivec3(floor(from)), 0).a * 255.0 + 0.5) & 63) != int(own.z + 0.5)) discard;
        color = vec4(texelFetch(colors, ivec3(floor(vec3(own.xy, from.z))), 0).rgb, 1.0);
        return;
    }
    float there = texture(font, at).r * own.w;
    if (own.z < -1.5) {
        color = vec4(vec3(own.z < -2.5 ? 0.03 : 0.97) * there, there);
        return;
    }
    ivec3 pixel = ivec3(floor(vec3(clamp(from.x, own.x, own.y), from.yz)));
    /* Something in front of it, such as a menu, is on another layer. */
    if (own.z >= 0.0 && (int(texelFetch(colors, ivec3(floor(from)), 0).a * 255.0 + 0.5) & 63) != int(own.z + 0.5)) discard;
    color = vec4(texelFetch(colors, pixel, 0).rgb * there, there);
}
)";

/* What is drawn from assets/ui: with colors of its own, or red, green and blue say how much of it is within the
 * outline, the rim and the fill, one on the other, which get the game's colors. */
const char *SHAPE_VERTEX = R"(#version 300 es
layout(location = 0) in vec2 place;
layout(location = 1) in vec2 cell;
layout(location = 2) in vec3 pixel;
layout(location = 3) in vec3 color0;
layout(location = 4) in vec3 color1;
layout(location = 5) in vec3 color2;
layout(location = 6) in vec4 how;
layout(location = 7) in vec2 kind;
out highp vec2 at;
out highp vec3 from;
flat out vec3 outline, rim, fill;
flat out vec4 look;
flat out highp ivec2 what;
void main() {
    at = cell;
    from = pixel;
    outline = color0;
    rim = color1;
    fill = color2;
    look = how;
    what = ivec2(kind);
    gl_Position = vec4(place, 0.0, 1.0);
}
)";
const char *SHAPE_FRAGMENT = R"(#version 300 es
precision highp float;
precision highp int;
precision highp sampler2DArray;
uniform sampler2D shapes;
uniform sampler2DArray colors;
in vec2 at;
in vec3 from;
flat in vec3 outline, rim, fill;
flat in vec4 look; // how opaque, times this light, plus that
flat in ivec2 what; // 0: colored, 1: as it is, 2: the game's own pixels; and which layers are in front of it
out vec4 color;
void main() {
    vec4 there = texture(shapes, at);
    if (what.x == 2 || what.y != 0) {
        vec4 own = texelFetch(colors, ivec3(floor(vec3(from.x, clamp(from.y, 0.0, 191.0), from.z))), 0);
        if ((int(own.a * 255.0 + 0.5) & what.y) != 0) discard;
        if (what.x == 2) {
            color = vec4(own.rgb, 1.0);
            return;
        }
    }
    if (what.x == 0) {
        vec3 mixed = mix(mix(outline, rim, there.g), fill, there.b);
        there = vec4(mixed * there.r, there.r);
    }
    color = vec4(there.rgb * look.y + there.a * look.z, there.a) * look.x;
}
)";

GLuint compile(const char *fragment, const char *vertex = VERTEX) {
    GLuint out = glCreateProgram();
    const char *sources[] = {vertex, fragment};
    for (int i = 0; i < 2; i++) {
        GLuint shader = glCreateShader(i ? GL_FRAGMENT_SHADER : GL_VERTEX_SHADER);
        glShaderSource(shader, 1, &sources[i], nullptr);
        glCompileShader(shader);
        GLint compiled = 0;
        glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
        if (!compiled) {
            char log[1024] = "";
            glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
            SDL_Log("Shader %.60s: %s", strchr(sources[i], '\n') + 1, log);
        }
        glAttachShader(out, shader);
        glDeleteShader(shader);
    }
    glLinkProgram(out);
    GLint linked = 0;
    glGetProgramiv(out, GL_LINK_STATUS, &linked);
    if (linked) return out;
    char log[1024] = "";
    glGetProgramInfoLog(out, sizeof(log), nullptr, log);
    SDL_Log("Shader: %s", log);
    return 0;
}

void save_settings() {
    if (FILE *file = fopen(settings.c_str(), "w")) {
        fprintf(file, "%d\n", layout);
        fclose(file);
    }
}

/* The DS's own picture within a place that may be wider. */
Rect own(const Rect &r, bool is_wide) {
    if (!is_wide) return r;
    float width = r.w * WIDTH / (WIDTH + columns * 2);
    return {r.x + (r.w - width) / 2, r.y, width, r.h};
}

/* As large as fits into this area, in its middle. */
Rect fit(float x, float y, float w, float h, float shape = SHAPE) {
    float width = std::min(w, h * shape), height = width / shape;
    /* 342 columns are not quite 16:9: no thin line at the edge for that. */
    if (h - height < h * 0.01f) height = h;
    return {roundf(x + (w - width) / 2), roundf(y + (h - height) / 2), roundf(width), roundf(height)};
}

bool second_display() {
#ifdef __ANDROID__
    return has_second;
#else
    return false;
#endif
}

/* On a display of its own the upper screen's sky has the whole width. */
GLuint strip; // what SkyStrip has made
bool sky_upper() { return pictures.only_sky && pictures.world && sky_program && world == LOWER && layout == DUAL && second_display(); }

/* Whether the menu on the lower screen has a pattern behind it that goes on beyond the screen. */
bool has_pattern() {
    int area = 0;
    for (const auto &s : text.shapes)
        if (s.Lower && s.Repeats && !s.Front && s.Alpha >= 1)
            area += std::max(0, std::min<int>(s.Clip[2], WIDTH) - std::max<int>(s.Clip[0], 0)) * (s.Clip[3] - s.Clip[1]);
    return area >= WIDTH * HEIGHT;
}

void update_split(int w, int h) {
    const bool wanted = (layout == WIDE || layout == DUAL) && !second_display() && w > h * 1.4f && columns > 0 && started &&
                        world == UPPER && title.splash < 0 && !title.logo;
    /* Once it is there, a picture without the pattern does not end it. */
    if (wanted && (split > 0 || has_pattern())) split = std::min(split + SPLIT_STEP, 1.f);
    else split = std::max(split - SPLIT_STEP * 1.5f, 0.f);
}

void arrange(int w, int h, Rect out[2]) {
    out[UPPER] = out[LOWER] = {};
    limits[UPPER] = limits[LOWER] = {0, 0, float(w), float(h)};
    wide[UPPER] = wide[LOWER] = false;
    bool landscape = w >= h;
    auto fill = [&](int screen) {
        wide[screen] = columns > 0 && (screen == world || screen == LOWER || sky_upper());
        out[screen] = fit(0, 0, w, h, wide[screen] ? float(WIDTH + columns * 2) / HEIGHT : SHAPE);
    };
    if (layout == DUAL && second_display()) {
        fill(UPPER);
        return;
    }
    merged = false;
    if (layout == WIDE || layout == DUAL) {
        if (!started) return;
        if (alone >= 0) {
            fill(alone);
            return;
        }
        if (world < 0) {
            /* The logos at the start are bright on black: both as large as it goes, each in its half. */
            merged = true;
            out[UPPER] = out[LOWER] = fit(0, 0, w, h);
            out[UPPER].y -= h / 4;
            out[LOWER].y += h / 4;
            return;
        }
    }
    /* The lower screen is the one that is played on: the world, or a menu that has its place. */
    if ((layout == WIDE || layout == DUAL) && split > 0) {
        const float far = split * split * (3 - 2 * split), edge = roundf(w * (1 - far / 2)), all = WIDTH + columns * 2, full = float(h) / HEIGHT;
        const float unit = world == LOWER ? full : std::min(full, edge / WIDTH);
        /* The world comes in from the right. */
        wide[UPPER] = wide[LOWER] = true;
        out[LOWER] = {roundf((world == LOWER ? w : edge) / 2 - all * unit / 2), roundf((h - HEIGHT * unit) / 2), all * unit, HEIGHT * unit};
        out[UPPER] = {roundf(edge + w / 4.f - all * full / 2), 0, all * full, float(h)};
        limits[LOWER] = {0, 0, edge, float(h)};
        limits[UPPER] = {edge, 0, w - edge, float(h)};
    } else if (layout == WIDE || layout == DUAL) {
        fill(LOWER);
    } else if (layout == SIDE_BY_SIDE) {
        if (landscape) {
            out[UPPER] = fit(0, 0, w / 2, h);
            out[LOWER] = fit(w / 2, 0, w / 2, h);
        } else {
            out[UPPER] = fit(0, 0, w, h / 2);
            out[LOWER] = fit(0, h / 2, w, h / 2);
        }
    } else if (landscape) {
        /* The small one uses what the large one leaves free, a fifth of the width at least. */
        float large = std::min(h * SHAPE, w * 0.8f), rest = std::min(w - large, large / 2);
        float left = (w - large - rest) / 2;
        out[LOWER] = fit(left, 0, large, h);
        out[UPPER] = fit(left + large, 0, rest, h);
        out[UPPER].y = out[LOWER].y;
    } else {
        float height = w / SHAPE;
        out[LOWER] = {0, h - height, float(w), height};
        out[UPPER] = fit(0, 0, w, std::max(0.f, h - height));
    }
}

struct SoftSky {
    GLuint program = 0, texture = 0, buffer = 0;
    int width = 0;

    void start() {
        program = compile(SOFT);
        glUseProgram(program);
        glUniform4f(glGetUniformLocation(program, "place"), -1, -1, 1, 1);
    }

    /* from: the first row that is seen. */
    GLuint draw(GLuint sky, int from) {
        if (!program) return sky;
        glActiveTexture(GL_TEXTURE0);
        if (width != WIDTH + columns * 2) {
            width = WIDTH + columns * 2;
            if (!texture) glGenTextures(1, &texture);
            if (!buffer) glGenFramebuffers(1, &buffer);
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, HEIGHT, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
            for (GLenum side : {GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER}) glTexParameteri(GL_TEXTURE_2D, side, GL_LINEAR);
            for (GLenum side : {GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T}) glTexParameteri(GL_TEXTURE_2D, side, GL_CLAMP_TO_EDGE);
            glBindFramebuffer(GL_FRAMEBUFFER, buffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        }
        glBindTexture(GL_TEXTURE_2D, sky);
        glBindFramebuffer(GL_FRAMEBUFFER, buffer);
        glViewport(0, 0, width, HEIGHT);
        glUseProgram(program);
        glClear(GL_COLOR_BUFFER_BIT);
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, from, width, HEIGHT - from);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisable(GL_SCISSOR_TEST);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        return texture;
    }
} soft_sky;

struct SkyStrip {
    static constexpr int ROWS = 64;
    GLuint program = 0, texture = 0, buffer = 0;
    GLint moon_at = -1, scale_at = -1, lights_at = -1, bare_at = -1;
    int width = 0, scale = 0;
    uint32_t number = 0;
    bool was_alone = false, was_bare = false;

    void start() {
        std::string text = STRIP;
        text.replace(text.find("SMOOTH_SOURCE"), 13, melonDS::GLRenderer::SmoothSource());
        program = compile(text.c_str(), STRIP_ROWS);
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "sky"), 0);
        glUniform1i(glGetUniformLocation(program, "whole"), 1);
        glUniform1i(glGetUniformLocation(program, "plain"), 2);
        lights_at = glGetUniformLocation(program, "lights");
        moon_at = glGetUniformLocation(program, "moon");
        scale_at = glGetUniformLocation(program, "scale");
        bare_at = glGetUniformLocation(program, "bare");
    }

    /* whole: as the game has it, for the moon. bare: without anything in it. */
    GLuint draw(GLuint sky, GLuint whole, bool alone, bool bare, int wanted) {
        if (!program) return sky;
        if (texture && pictures.sky_number && number == pictures.sky_number && was_alone == alone && was_bare == bare && width == WIDTH + columns * 2 && scale == wanted) return texture;
        number = pictures.sky_number;
        was_alone = alone;
        was_bare = bare;
        glActiveTexture(GL_TEXTURE0);
        if (width != WIDTH + columns * 2 || scale != wanted) {
            width = WIDTH + columns * 2;
            scale = wanted;
            if (!texture) glGenTextures(1, &texture);
            if (!buffer) glGenFramebuffers(1, &buffer);
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width * scale, ROWS * scale, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
            for (GLenum side : {GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER}) glTexParameteri(GL_TEXTURE_2D, side, GL_LINEAR);
            for (GLenum side : {GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T}) glTexParameteri(GL_TEXTURE_2D, side, GL_CLAMP_TO_EDGE);
            glBindFramebuffer(GL_FRAMEBUFFER, buffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
        }
        glBindTexture(GL_TEXTURE_2D, sky);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, whole);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, pictures.plain_sky);
        glActiveTexture(GL_TEXTURE0);
        glBindFramebuffer(GL_FRAMEBUFFER, buffer);
        glViewport(0, 0, width * scale, ROWS * scale);
        glUseProgram(program);
        glUniform3f(moon_at, pictures.moon_x, pictures.moon_y, alone && pictures.moon);
        const auto lights = alone ? pictures.lights : std::array<float, 4>{};
        glUniform4f(lights_at, lights[0], lights[1], lights[2] > lights[0] ? lights[2] : -9, lights[3]);
        glUniform1f(scale_at, scale);
        glUniform1i(bare_at, bare);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, ROWS + 2);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        return texture;
    }
} sky_strip;

constexpr int CELL_SIDE = 8;

/* Textures with a value per place, which are drawn once for all displays. */
struct Table {
    GLuint texture = 0, buffer = 0, program = 0;
    int width = 0;

    void draw(int new_width, int height, int layers) {
        if (width != new_width) {
            width = new_width;
            if (!texture) glGenTextures(1, &texture);
            if (!buffer) glGenFramebuffers(1, &buffer);
            glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
            glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_R8, width, height, layers, 0, GL_RED, GL_UNSIGNED_BYTE, nullptr);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glBindFramebuffer(GL_FRAMEBUFFER, buffer);
            GLenum all[4];
            for (int i = 0; i < layers; i++)
                glFramebufferTextureLayer(GL_FRAMEBUFFER, all[i] = GL_COLOR_ATTACHMENT0 + i, texture, 0, i);
            glDrawBuffers(layers, all);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, buffer);
        glViewport(0, 0, width, height);
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D_ARRAY, pictures.picture);
        /* Without this it was whatever the renderer had left there: its sprites then read nothing from their tiles. */
        glActiveTexture(GL_TEXTURE3);
        glBindTexture(GL_TEXTURE_2D, pictures.sky);
        for (GLenum kind : {GL_TEXTURE_2D, GL_TEXTURE_2D_ARRAY}) {
            glActiveTexture(kind == GL_TEXTURE_2D ? GL_TEXTURE3 : GL_TEXTURE0);
            for (GLenum side : {GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T}) glTexParameteri(kind, side, GL_CLAMP_TO_EDGE);
            for (GLenum way : {GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER}) glTexParameteri(kind, way, GL_LINEAR);
        }
        glClear(GL_COLOR_BUFFER_BIT); /* so that the graphics chip need not load what was there */
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
} cells;

int world_size = 1; /* pixels of the world per pixel of the DS */

/* A program that draws cells. */
struct Step {
    GLuint program = 0;
    GLint place = -1, layer = -1, wanted = -1, part = -1, across = -1, from = -1, last = -1, scale = -1, whole = -1, row = -1, simple = -1;

    bool start(const char *fragment) {
        program = compile(fragment, CELLS);
        if (!program) return false;
        glUseProgram(program);
        const char *names[] = {"picture", "lines", "world", "sky", "cells", "found"};
        for (int i = 0; i < 6; i++) glUniform1i(glGetUniformLocation(program, names[i]), i);
        const std::pair<GLint *, const char *> all[] = {
            {&place, "place"}, {&layer, "layer"}, {&wanted, "wanted"}, {&part, "part"}, {&across, "across"},
            {&from, "from"}, {&last, "last"}, {&scale, "scale"}, {&whole, "whole"}, {&row, "row"}, {&simple, "simple"}};
        for (const auto &[at, name] : all) *at = glGetUniformLocation(program, name);
        return true;
    }

    void draw_table(int picture, int kind, int rows = 1) const {
        const int width = WIDTH + columns * 2, number = (width + CELL_SIDE - 1) / CELL_SIDE;
        glUseProgram(program);
        glUniform1i(layer, picture);
        glUniform1i(wanted, kind);
        glUniform2f(part, width, HEIGHT);
        glUniform1i(across, number);
        glUniform1i(from, picture);
        glUniform2i(last, width - 1, HEIGHT - 1);
        for (int i = 0; i < rows; i++) {
            if (rows > 1) {
                glUniform1i(row, i);
                glColorMask(i == 0, i == 1, i == 2, i == 3);
            }
            glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, number * (HEIGHT / CELL_SIDE));
        }
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    }

    void draw(const Rect &r, int which_cells, int kind, int picture, int w, int h, bool is_wide) const {
        glUseProgram(program);
        const float first = is_wide ? 0 : columns;
        const int number = (WIDTH + columns * 2 + CELL_SIDE - 1) / CELL_SIDE;
        glUniform4f(place, r.x / w * 2 - 1, 1 - r.y / h * 2, (r.x + r.w) / w * 2 - 1, 1 - (r.y + r.h) / h * 2);
        glUniform1i(layer, which_cells);
        glUniform1i(wanted, kind);
        glUniform2f(part, first, WIDTH + columns * 2 - first);
        glUniform1i(across, number);
        glUniform1i(from, picture);
        glUniform2i(last, WIDTH + columns * 2 - 1, HEIGHT - 1);
        glUniform1f(scale, std::max(1.f, r.h / HEIGHT));
        glUniform2f(whole, WIDTH + columns * 2, HEIGHT);
        glUniform1i(simple, world_size * HEIGHT * 1.3f > r.h);
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, number * (HEIGHT / CELL_SIDE));
    }
} plain, outlines, clouds, the_world, compare, lines;

struct Shades {
    GLuint program = 0;
    GLint place_at = -1, box_at = -1, bounds_at = -1, shade_at = -1, left_at = -1;

    void start() {
        program = compile(SHADE, SHADE_CORNERS);
        if (!program) return;
        glUseProgram(program);
        const char *names[] = {"dark", "field", "mask", "body"};
        for (int i = 0; i < 4; i++) glUniform1i(glGetUniformLocation(program, names[i]), 6 + i);
        place_at = glGetUniformLocation(program, "place");
        box_at = glGetUniformLocation(program, "box");
        bounds_at = glGetUniformLocation(program, "bounds");
        shade_at = glGetUniformLocation(program, "shade");
        left_at = glGetUniformLocation(program, "left");
    }

    void draw(const Rect &r, int w, int h, bool is_wide) const {
        const auto &all = pictures.shade;
        if (!program || !all.Dark) return;
        const float first = is_wide ? 0 : columns, last = WIDTH + columns * 2 - first, whole = WIDTH + columns * 2;
        /* It may be on its way from beyond the box. */
        const float more = all.Left > 0 ? 12 : 0;
        const float x0 = std::max(all.Box[0] - more, first), x1 = std::min(all.Box[2] + more, last);
        const float y0 = std::max(all.Box[1] - more, 0.f), y1 = std::min(all.Box[3] + more, float(HEIGHT));
        if (x0 >= x1 || y0 >= y1) return;
        glUseProgram(program);
        auto across = [&](float x) { return (r.x + (x - first) / (last - first) * r.w) / w * 2 - 1; };
        auto down = [&](float y) { return 1 - (r.y + y / HEIGHT * r.h) / h * 2; };
        glUniform4f(place_at, across(x0), down(y0), across(x1), down(y1));
        glUniform4f(box_at, x0 / whole, y0 / HEIGHT, x1 / whole, y1 / HEIGHT);
        glUniform4f(bounds_at, all.Box[0] / whole, all.Box[1] / HEIGHT, all.Box[2] / whole, all.Box[3] / HEIGHT);
        glUniform3fv(shade_at, 1, all.Color);
        glUniform1f(left_at, all.Left);
        const GLuint textures[] = {all.Dark, all.Field, all.Mask, all.Body};
        for (int i = 0; i < 4; i++) {
            glActiveTexture(GL_TEXTURE6 + i);
            glBindTexture(GL_TEXTURE_2D, textures[i]);
        }
        glBlendFunc(GL_ZERO, GL_SRC_COLOR);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        for (int i = 0; i < 4; i++) {
            glActiveTexture(GL_TEXTURE6 + i);
            glBindTexture(GL_TEXTURE_2D, 0);
        }
        glActiveTexture(GL_TEXTURE0);
    }
} shades;

/* What LINES and COMPARE find, for both screens. */
struct Compared {
    static constexpr int LAYERS = 2;
    GLuint found = 0, buffers[LAYERS] = {}, rare = 0, rare_buffers[LAYERS] = {};
    int width = 0;

    void draw(const bool wanted[LAYERS]) {
        const int new_width = WIDTH + columns * 2 + 1;
        if (width != new_width) {
            width = new_width;
            if (!found) {
                glGenTextures(1, &found);
                glGenFramebuffers(LAYERS, buffers);
                glGenTextures(1, &rare);
                glGenFramebuffers(LAYERS, rare_buffers);
            }
            glBindTexture(GL_TEXTURE_2D_ARRAY, rare);
            glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_R8, width - 1, HEIGHT, LAYERS, 0, GL_RED, GL_UNSIGNED_BYTE, nullptr);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glBindTexture(GL_TEXTURE_2D_ARRAY, found);
            glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA32UI, width, HEIGHT + 1, LAYERS, 0, GL_RGBA_INTEGER, GL_UNSIGNED_INT,
                         nullptr);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            for (int i = 0; i < LAYERS; i++) {
                glBindFramebuffer(GL_FRAMEBUFFER, buffers[i]);
                glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, found, 0, i);
                glBindFramebuffer(GL_FRAMEBUFFER, rare_buffers[i]);
                glFramebufferTextureLayer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, rare, 0, i);
            }
        }
        const std::pair<GLenum, GLuint> all[] = {{GL_TEXTURE_2D_ARRAY, pictures.picture}, {GL_TEXTURE_2D_ARRAY, rare},
                                                 {GL_TEXTURE_2D, 0}, {GL_TEXTURE_2D, strip}, {GL_TEXTURE_2D_ARRAY, cells.texture}};
        for (int i = 0; i < 5; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            glBindTexture(all[i].first, all[i].second);
        }
        glActiveTexture(GL_TEXTURE0);
        const GLuint nothing[4] = {};
        const GLfloat many[4] = {0.25f, 0, 0, 0};
        for (int i = 0; i < LAYERS; i++) {
            if (!wanted[i]) continue;
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, rare_buffers[i]);
            glViewport(0, 0, width - 1, HEIGHT);
            glClearBufferfv(GL_COLOR, 0, many);
            lines.draw_table(i, 3);
            glBindTexture(GL_TEXTURE_2D_ARRAY, rare);
            glActiveTexture(GL_TEXTURE0);
            glBindFramebuffer(GL_FRAMEBUFFER, buffers[i]);
            glViewport(0, 0, width, HEIGHT + 1);
            glClearBufferuiv(GL_COLOR, 0, nothing);
            compare.draw_table(i, 4, 4);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
} compared;

bool can_compose() { return lines.program && cells.program && plain.program && outlines.program && clouds.program && the_world.program && compare.program; }

void draw_composed(const Rect &r, int layer, int w, int h, bool is_wide) {
    if (r.w <= 0) return;
    constexpr int BEHIND = 2;
    if (!merged) {
        glDisable(GL_BLEND);
        plain.draw(r, BEHIND, 0, BEHIND, w, h, is_wide);
        clouds.draw(r, BEHIND, 1, BEHIND, w, h, is_wide);
        glEnable(GL_BLEND);
        glBlendEquation(GL_FUNC_ADD);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        the_world.draw(r, layer, 2, 0, w, h, is_wide);
        shades.draw(r, w, h, is_wide);
        glBlendFunc(GL_ONE, GL_SRC_ALPHA);
    }
    plain.draw(r, layer, 0, layer, w, h, is_wide);
    outlines.draw(r, layer, 1, layer, w, h, is_wide);
}

void draw_sky(const Rect &r, int w, int h) {
    if (r.w <= 0) return;
    glDisable(GL_BLEND);
    glUseProgram(sky_program);
    glUniform4f(sky_place_at, r.x / w * 2 - 1, 1 - r.y / h * 2, (r.x + r.w) / w * 2 - 1, 1 - (r.y + r.h) / h * 2);
    glUniform2f(sky_light_at, pictures.light, pictures.more);
    glActiveTexture(GL_TEXTURE3);
    glBindTexture(GL_TEXTURE_2D, pictures.sky);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindTexture(GL_TEXTURE_2D, strip);
    glActiveTexture(GL_TEXTURE0);
}

void draw_screen(const Rect &r, int layer, int w, int h, int size, bool is_wide) {
    if (r.w <= 0) return;
    float first = is_wide ? 0 : columns, shown_columns = WIDTH + (is_wide ? columns * 2 : 0);
    glUniform4f(place_at, r.x / w * 2 - 1, 1 - r.y / h * 2, (r.x + r.w) / w * 2 - 1, 1 - (r.y + r.h) / h * 2);
    glUniform1f(layer_at, layer);
    glUniform2f(part_at, first * size, (first + shown_columns) * size);
    glUniform2f(size_at, (WIDTH + columns * 2) * size, HEIGHT * size);
    glUniform2f(scale_at, std::max(1.f, r.w / (shown_columns * size)), std::max(1.f, r.h / (HEIGHT * size)));
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}

/* Around this point of the DS's screen, which the rectangle shows. */
void draw_art(Art art, const Rect &r, float x, float y, float scale, float light, float age, int w, int h) {
    const Picture &p = arts[art];
    float unit = r.h / HEIGHT, half_w = p.w / 2, half_h = p.h / 2;
    float left = r.x + (x - half_w * scale) * unit, right = r.x + (x + half_w * scale) * unit;
    float top = r.y + (y - half_h * scale) * unit, bottom = r.y + (y + half_h * scale) * unit;
    glUniform4f(art_place_at, left / w * 2 - 1, 1 - top / h * 2, right / w * 2 - 1, 1 - bottom / h * 2);
    /* Where the game has the logo tells the cells apart. */
    glUniform4f(art_box_at, 125 - half_w, 86.5f - half_h, 125 + half_w, 86.5f + half_h);
    glUniform1f(art_age_at, age);
    glUniform1f(art_light_at, light);
    glBindTexture(GL_TEXTURE_2D, p.texture);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}

void draw_title(const Rect rects[2], const bool is_wide[2], int w, int h) {
    bool splash = title.splash >= 0;
    if (!splash && (merged || world == UPPER || (!title.logo && !title.text))) return;
    glUseProgram(art_program);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, title.own);
    glActiveTexture(GL_TEXTURE0);
    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    const Rect upper = own(rects[UPPER], is_wide[UPPER]), lower = own(rects[LOWER], is_wide[LOWER]);
    /* With one screen in sight all of it is in front of the world. */
    bool together = !upper_visible && columns > 0;
    if (splash) {
        if (lower.w > 0) {
            /* In one picture the small print is narrower than the logo, and both are in the middle as a group.
             * There each screen is moved by a quarter of the height. */
            draw_art(SPLASH, lower, 128, merged ? 84 : 106, merged ? 0.78f : 1, title.splash, -1, w, h);
        }
    } else {
        /* The game brings the copyright at once, a while after the logo. */
        constexpr int COPYRIGHT_COMES = 168;
        bool copyright = title.age >= COPYRIGHT_COMES && arts[COPYRIGHT].texture;
        /* What is new about it pops up with that. */
        constexpr float POPS = 18;
        const float since = std::min((title.age - COPYRIGHT_COMES) / POPS, 1.f) - 1;
        const float deluxe = since < -1 || !arts[DELUXE].texture ? 0 : 1 + 2.7f * since * since * since + 1.7f * since * since;
        if (title.logo && arts[LOGO].texture && (upper.w > 0 || (together && lower.w > 0))) {
            if (upper.w > 0) {
                /* A little smaller than the game has it: there is more below it. */
                draw_art(LOGO, upper, 126, 69, 0.72f, 1, title.age, w, h);
                if (deluxe > 0) draw_art(DELUXE, upper, 128, 136, 0.79f * deluxe, 1, title.age, w, h);
                if (copyright) draw_art(COPYRIGHT, upper, 128, 173, 0.85f, 1, title.age, w, h);
            } else {
                draw_art(LOGO, lower, 128, 63, 0.64f, 1, title.age, w, h);
                if (deluxe > 0) draw_art(DELUXE, lower, 128, 122.5f, 0.66f * deluxe, 1, title.age, w, h);
                if (copyright) draw_art(COPYRIGHT, lower, 128, 179, 0.56f, 1, title.age, w, h);
            }
        }
        if (title.text && arts[TOUCH].texture && lower.w > 0) {
            bool corner = title.text == 2;
            if (together) draw_art(TOUCH, lower, 128, corner ? 176 : 150, 0.7f, title.text_light, -1, w, h);
            else draw_art(TOUCH, lower, corner ? 197.5f : 128, corner ? 176 : 104, corner ? 0.7f : 1, title.text_light, -1, w, h);
        }
    }
    glDisable(GL_BLEND);
}

/* The corners of a box, in the DS's pixels: only what is between them is stretched. */
constexpr float BOX_CORNER = 16, BOX_SIDE = 48;

void draw_letters(const Rect rects[2], const bool is_wide[2], int w, int h, size_t from, size_t to);

/* The game puts the letters of a talk down one to three at a time, every other picture. Here they come one after the other,
 * each within a moment. */
struct Flow {
    struct Seen {
        Letter letter;
        double born;
    };
    std::vector<Seen> before;
    double last = 0;

    void update(std::vector<Letter> &letters) {
        constexpr double STEP = 0.022, WHOLE = 0.11, MOST = 0.08;
        constexpr size_t FEW = 4; /* more at once are a page that has been there or a menu */
        const double now = std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count();
        static std::vector<Seen> seen;
        static std::vector<size_t> fresh;
        seen.clear();
        fresh.clear();
        for (const Letter &l : letters) {
            const auto old = std::find_if(before.begin(), before.end(), [&](const Seen &s) {
                return s.letter.x == l.x && s.letter.y == l.y && s.letter.glyph == l.glyph && s.letter.layer == l.layer && s.letter.lower == l.lower;
            });
            if (old == before.end()) fresh.push_back(seen.size());
            seen.push_back({l, old == before.end() ? now - 1 : old->born});
        }
        /* Written, if all that was there still is. */
        if (fresh.size() <= FEW) {
            std::sort(fresh.begin(), fresh.end(), [&](size_t a, size_t b) {
                const Letter &one = seen[a].letter, &two = seen[b].letter;
                return one.y != two.y ? one.y < two.y : one.x < two.x;
            });
            for (size_t i : fresh)
                if (letters::font()[seen[i].letter.glyph].style == letters::TEXT) last = seen[i].born = std::clamp(last + STEP, now, now + MOST);
        }
        for (size_t i = 0; i < letters.size(); i++) {
            const float part = float(std::clamp((now - seen[i].born) / WHOLE, 0.0, 1.0));
            letters[i].there = part * part * (3 - 2 * part);
        }
        before.swap(seen);
    }
} flow;

/* The game moves the bubbles and what is on them in every third picture only, and lets them vanish before they are gone.
 * Here they are always on their way from where they were to where they are, as the world is: see GLRenderer3D::sTween. */
struct Glide {
    using Shape = melonDS::GLRenderer::sShownShape;
    struct Seen {
        Shape shape;
        float x, y; /* how far from there it is shown */
        int left; /* that many pictures until it is there */
        int age; /* since it moved */
        float step = 0; /* how much it goes down with each picture */
    };
    static constexpr int RHYTHM = 3, FADE = 5;
    std::vector<Seen> before;
    Text last;  /* the picture before, if it had a bubble */
    Text ghost; /* what the game does not show any more */
    float ghost_step = 0;
    int ghost_left = 0;
    GLuint kept = 0;
    int kept_columns = -1;

    static bool glides(const Shape &s) { return s.Kind == shapes::BUBBLE || s.Kind == shapes::NAME || s.Kind == shapes::ARROW; }
    static bool holds(const Shape &s, const Letter &l) {
        return s.Lower == l.lower && l.order <= s.Order && l.x + 6 >= s.Place[0] && l.x + 6 <= s.Place[0] + s.Place[2] && l.y + 8 >= s.Place[1] &&
               l.y + 8 <= s.Place[1] + s.Place[5];
    }

    /* The letters get their colors from the picture that they were in. It is still there, the one before the last. */
    void keep_colors(GLuint from) {
        if (kept_columns != columns) {
            kept_columns = columns;
            glDeleteTextures(1, &kept);
            glGenTextures(1, &kept);
            glBindTexture(GL_TEXTURE_2D_ARRAY, kept);
            glTexStorage3D(GL_TEXTURE_2D_ARRAY, 1, GL_RGBA8, WIDTH + columns * 2, HEIGHT, 2);
            for (GLenum side : {GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER}) glTexParameteri(GL_TEXTURE_2D_ARRAY, side, GL_NEAREST);
        }
        GLuint buffer;
        glGenFramebuffers(1, &buffer);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, buffer);
        glBindTexture(GL_TEXTURE_2D_ARRAY, kept);
        for (int i = 0; i < 2; i++) {
            glFramebufferTextureLayer(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, from, 0, i);
            glCopyTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, i, 0, 0, WIDTH + columns * 2, HEIGHT);
        }
        glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
        glDeleteFramebuffers(1, &buffer);
        ghost.colors = kept;
    }

    void update(Text &text) {
        static std::vector<Seen> seen;
        seen.clear();
        text.moves.assign(text.shapes.size(), {0.f, 0.f});
        const Shape *bubble = nullptr;
        for (const Shape &s : text.shapes)
            if (s.Kind == shapes::BUBBLE) bubble = &s;
        const bool had = std::any_of(before.begin(), before.end(), [](const Seen &s) { return s.shape.Kind == shapes::BUBBLE; });
        /* It comes from below. */
        const float enters = bubble && !had && bubble->Place[1] > 130 ? HEIGHT - bubble->Place[1] : 0;
        bool moving = false;
        for (size_t i = 0; i < text.shapes.size(); i++) {
            const Shape &s = text.shapes[i];
            if (!glides(s)) continue;
            const Seen *old = nullptr;
            float nearest = 40;
            /* The arrow and its shadow are close to each other, and only their order tells them apart. */
            const bool arrow = s.Kind == shapes::ARROW;
            int place = arrow ? int(std::count_if(seen.begin(), seen.end(), [](const Seen &o) { return o.shape.Kind == shapes::ARROW; })) : 0;
            for (const Seen &o : before) {
                if (o.shape.Kind != s.Kind || o.shape.Lower != s.Lower || (arrow ? place-- != 0 : o.shape.Order != s.Order)) continue;
                const float far = fabsf(o.shape.Place[0] - s.Place[0]) + fabsf(o.shape.Place[1] - s.Place[1]);
                if (far < nearest) nearest = far, old = &o;
            }
            Seen now{s, 0, 0, 0, 100};
            if (!old) {
                if (enters > 0 && s.Kind != shapes::ARROW) now.y = enters, now.left = RHYTHM, now.age = 0;
            } else if (nearest > 0) {
                /* As long as it was there before; if that was long, the game's rhythm. */
                now.left = old->age + 1 > RHYTHM + 1 ? RHYTHM : old->age + 1;
                now.x = old->shape.Place[0] + old->x - s.Place[0];
                now.y = old->shape.Place[1] + old->y - s.Place[1];
                now.age = 0;
            } else {
                now = *old;
                now.shape = s;
                now.age++;
            }
            if (now.left > 0) {
                now.step = -now.y / now.left;
                now.x -= now.x / now.left;
                now.y -= now.y / now.left;
                now.left--;
            } else now.x = now.y = 0;
            text.moves[i] = {now.x, now.y};
            moving |= now.x != 0 || now.y != 0;
            seen.push_back(now);
        }
        if (moving)
            for (Letter &l : text.letters)
                for (size_t i = text.shapes.size(); i-- > 0;)
                    if (glides(text.shapes[i]) && holds(text.shapes[i], l)) {
                        l.move_x = text.moves[i].first, l.move_y = text.moves[i].second;
                        break;
                    }

        if (ghost_left > 0 && --ghost_left > 0) {
            for (Letter &l : ghost.letters) {
                l.move_y += ghost_step;
                if (ghost_step == 0) l.there = float(ghost_left) / FADE;
            }
            for (auto &move : ghost.moves) move.second += ghost_step;
        }
        if (bubble && ghost_step > 0) ghost_left = 0;
        const auto written = [](const Letter &l) { return letters::font()[l.glyph].style == letters::TEXT; };
        const auto body = [&](const Text &from) {
            size_t count = 0;
            for (const Letter &l : from.letters)
                for (const Shape &s : from.shapes)
                    if (s.Kind == shapes::BUBBLE && holds(s, l) && written(l)) { count++; break; }
            return count;
        };
        if (had && !bubble && last.colors) {
            /* On its way down: it goes on until nothing is seen of it. */
            float way = 0, there = HEIGHT;
            for (const Seen &s : before)
                if (s.shape.Kind == shapes::BUBBLE) way = s.step, there = s.shape.Place[1] + s.y;
            if (way > 1 && there > 130) {
                ghost = {};
                for (size_t i = 0; i < last.shapes.size(); i++) {
                    if (last.shapes[i].Kind != shapes::BUBBLE && last.shapes[i].Kind != shapes::NAME) continue;
                    ghost.shapes.push_back(last.shapes[i]);
                    ghost.shapes.back().Front = 0;
                    ghost.moves.push_back({last.moves[i].first, last.moves[i].second + way});
                }
                for (const Letter &l : last.letters)
                    if (std::any_of(ghost.shapes.begin(), ghost.shapes.end(), [&](const Shape &s) { return holds(s, l); })) {
                        ghost.letters.push_back(l);
                        ghost.letters.back().move_y += way;
                    }
                ghost_step = way;
                ghost_left = int((HEIGHT + 12 - there) / way) + 1;
                keep_colors(last.colors);
            }
        } else if (had && bubble && last.colors) {
            /* The next page: the last one fades. */
            const size_t was = body(last), is = body(text);
            if (was > 4 && is * 2 < was) {
                ghost = {};
                for (const Letter &l : last.letters) {
                    const bool still = std::any_of(text.letters.begin(), text.letters.end(), [&](const Letter &o) { return o.x == l.x && o.y == l.y && o.glyph == l.glyph; });
                    if (!still && written(l) && std::any_of(last.shapes.begin(), last.shapes.end(), [&](const Shape &s) { return s.Kind == shapes::BUBBLE && holds(s, l); }))
                        ghost.letters.push_back(l);
                }
                for (Letter &l : ghost.letters) l.there = 1 - 1.f / FADE;
                ghost_step = 0;
                ghost_left = FADE - 1;
                keep_colors(last.colors);
            }
        }
        before.swap(seen);
        if (bubble) last = text;
        else last = {};
    }
} glide;
Text *drawn = &text; /* that, or the ghost */

/* And the letters that are on them. Returns where the button for the menu is. */
Rect draw_shapes(const Rect rects[2], const bool is_wide[2], int w, int h) {
    using Shape = melonDS::GLRenderer::sShownShape;
    constexpr int FLOATS = 22;
    static std::vector<float> corners;
    corners.clear();
    struct Part {
        GLuint texture;
        size_t start;
        size_t letters; /* that many are behind it */
    };
    static std::vector<Part> parts;
    parts.clear();
    /* Those with the highest order are the hindmost. */
    std::stable_sort(drawn->letters.begin(), drawn->letters.end(), [](const Letter &a, const Letter &b) { return a.order > b.order; });
    size_t letter = 0;
    Rect menu_button;
    /* The game has no feather: it is there with the button for the menu. */
    auto &all = drawn->shapes;
    const auto button = std::find_if(all.begin(), all.end(), [](const Shape &s) { return s.Kind == shapes::BUTTON; });
    if (button != all.end() && std::none_of(all.begin(), all.end(), [](const Shape &s) { return s.Kind == shapes::FEATHER; })) {
        Shape feather = *button;
        const size_t at = button - all.begin() + 1;
        feather.Kind = shapes::FEATHER;
        feather.Place[0] -= FEATHER;
        feather.Clip[0] = std::max<int>(feather.Clip[0] - int(FEATHER), -columns);
        if (at <= drawn->moves.size() && at > 0) drawn->moves.insert(drawn->moves.begin() + at, drawn->moves[at - 1]);
        all.insert(all.begin() + at, feather);
    }
    for (size_t number = 0; number < drawn->shapes.size(); number++) {
        const Shape &s = drawn->shapes[number];
        const auto [move_x, move_y] = number < drawn->moves.size() ? drawn->moves[number] : std::pair(0.f, 0.f);
        if (rects[s.Lower].w <= 0) continue;
        Rect r = own(rects[s.Lower], is_wide[s.Lower]);
        const float unit = r.h / HEIGHT, beyond = split > 0 || drawing_second ? ceilf(r.y / unit) : 0;
        /* It belongs into the corner. */
        if (is_wide[s.Lower] && (s.Kind == shapes::BUTTONS || s.Kind == shapes::PEN)) r.x -= columns * unit;
        if (is_wide[s.Lower] && s.Kind >= shapes::SIGNAL && s.Kind < shapes::FILL) {
            r.x -= (columns - SIGNAL_EDGE) * unit;
            r.y -= SIGNAL_EDGE * unit;
        }
        if (s.Kind == shapes::BUTTON || s.Kind == shapes::FEATHER) {
            if (is_wide[s.Lower]) r.x += columns * unit;
            /* It stays at the upper edge. */
            if (drawing_second && second_world.w > 0) r.y = 0;
            const float to_button = s.Kind == shapes::FEATHER ? FEATHER : 0;
            const float x = s.Place[0] + to_button - BETWEEN, y = s.Place[1] - ROOM;
            menu_button = {r.x + x * unit, r.y + y * unit, (s.Place[2] + BETWEEN + ROOM) * unit, (s.Place[5] + ROOM * 2) * unit};
        }
        /* Its middle is half a pixel beside that of the disc below it. The game's own pixels hide that. */
        if (s.Kind == shapes::WHEEL) {
            r.x += 0.5f * unit;
            r.y += 0.5f * unit;
        }
        const bool pixels = s.Kind == melonDS::GLRenderer::PIXELS, redrawn = s.Kind == melonDS::GLRenderer::PICTURE;
        const GLuint texture = redrawn ? menus::texture(s.Picture) : shape_texture;
        while (letter < drawn->letters.size() && drawn->letters[letter].order > s.Order) letter++;
        if (parts.empty() || parts.back().texture != texture || parts.back().letters != letter)
            parts.push_back({texture, corners.size() / FLOATS, letter});
        const float low = is_wide[s.Lower] ? -columns : 0, high = is_wide[s.Lower] ? WIDTH + columns : WIDTH;
        float clip[] = {std::max<float>(s.Clip[0], low), float(s.Clip[1]), std::min<float>(s.Clip[2], high), float(s.Clip[3])};
        if (!pixels && !redrawn && s.Kind >= shapes::KINDS) continue;
        if (s.Kind == shapes::FILL) {
            /* Whatever there is of the display. */
            clip[1] = -HEIGHT;
            clip[3] = HEIGHT * 2;
        }
        if (move_x != 0 || move_y != 0) {
            /* The screen's edges stay where they are, the others go with it. */
            if (clip[0] <= low) clip[0] -= move_x;
            if (clip[1] <= 0) clip[1] -= move_y;
            if (clip[2] >= high) clip[2] -= move_x;
            if (clip[3] >= HEIGHT) clip[3] -= move_y;
        }
        const Rect cell = pixels ? Rect{} : redrawn ? Rect{0, 0, 1, 1} : shape_cells[s.Kind];
        const float *place = s.Place;
        int front = s.Front;
        auto corner = [&](float u, float v, float cell_u, float cell_v) {
            const float x = place[0] + u * place[2] + v * place[4], y = place[1] + u * place[3] + v * place[5];
            const float out[] = {(r.x + (x + move_x) * unit) / w * 2 - 1, 1 - (r.y + (y + move_y) * unit) / h * 2,
                                 cell.x + cell_u * cell.w, cell.y + cell_v * cell.h, x + columns, y, float(s.Lower),
                                 s.Colors[0][0], s.Colors[0][1], s.Colors[0][2], s.Colors[1][0], s.Colors[1][1], s.Colors[1][2],
                                 s.Colors[2][0], s.Colors[2][1], s.Colors[2][2], s.Alpha, s.Light[0], s.Light[1], 0,
                                 pixels ? 2.f : redrawn || s.Kind == shapes::WHEEL || s.Kind == shapes::RESETTI || s.Kind == shapes::BUTTERFLY ? 1.f : 0.f, float(front)};
            static_assert(std::size(out) == FLOATS);
            corners.insert(corners.end(), std::begin(out), std::end(out));
        };
        /* From u0 to u1 of it, which are these in its picture. */
        auto piece = [&](float u0, float u1, float v0, float v1, float cu0, float cu1, float cv0, float cv1) {
            if (place[3] == 0 && place[4] == 0) {
                /* Whatever is not turned ends where the game lets it. */
                auto cut = [](float &a, float &b, float &ca, float &cb, float origin, float way, float low, float high) {
                    float from = (low - origin) / way, to = (high - origin) / way;
                    if (from > to) std::swap(from, to);
                    const float a1 = std::max(a, from), b1 = std::min(b, to), slope = (cb - ca) / (b - a);
                    if (a1 >= b1) return false;
                    cb = ca + (b1 - a) * slope;
                    ca += (a1 - a) * slope;
                    a = a1;
                    b = b1;
                    return true;
                };
                if (!cut(u0, u1, cu0, cu1, place[0], place[2], clip[0], clip[2]) ||
                    !cut(v0, v1, cv0, cv1, place[1], place[5], clip[1], clip[3]))
                    return;
            }
            for (int i : {0, 1, 2, 2, 1, 3}) corner(i & 1 ? u1 : u0, i & 2 ? v1 : v0, i & 1 ? cu1 : cu0, i & 2 ? cv1 : cv0);
        };
        if (beyond > 0 && s.Repeats) {
            /* The pattern goes on above and below: with the rows that look like those. */
            float moved[6];
            std::copy(s.Place, s.Place + 6, moved);
            place = moved;
            front = 0;
            for (int way : {-PATTERN, PATTERN}) {
                moved[1] = s.Place[1] + way;
                clip[1] = std::max<float>(s.Clip[1] + way, way < 0 ? -beyond : HEIGHT);
                clip[3] = std::min<float>(s.Clip[3] + way, way < 0 ? 0 : HEIGHT + beyond);
                if (clip[1] < clip[3]) piece(0, 1, 0, 1, 0, 1, 0, 1);
            }
            clip[1] = s.Clip[1], clip[3] = s.Clip[3];
            place = s.Place;
            front = s.Front;
        }
        if (s.Kind == shapes::BOX) {
            const float u = BOX_CORNER / place[2], v = BOX_CORNER / place[5], c = BOX_CORNER / BOX_SIDE;
            const float us[] = {0, u, 1 - u, 1}, vs[] = {0, v, 1 - v, 1}, cs[] = {0, c, 1 - c, 1};
            for (int i = 0; i < 9; i++) {
                const int x = i % 3, y = i / 3;
                if (us[x] < us[x + 1] && vs[y] < vs[y + 1])
                    piece(us[x], us[x + 1], vs[y], vs[y + 1], cs[x], cs[x + 1], cs[y], cs[y + 1]);
            }
        } else {
            piece(0, 1, 0, 1, 0, 1, 0, 1);
        }
    }
    letter = 0;
    if (!corners.empty()) {
        glBindBuffer(GL_ARRAY_BUFFER, shape_buffer);
        glBufferData(GL_ARRAY_BUFFER, corners.size() * sizeof(float), corners.data(), GL_STREAM_DRAW);
    }
    for (size_t i = 0; i < parts.size(); i++) {
        if (parts[i].letters > letter) draw_letters(rects, is_wide, w, h, letter, parts[i].letters);
        letter = parts[i].letters;
        const size_t end = i + 1 < parts.size() ? parts[i + 1].start : corners.size() / FLOATS;
        if (end == parts[i].start) continue;
        glUseProgram(shape_program);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D_ARRAY, drawn->colors);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, parts[i].texture);
        glBindVertexArray(shape_array);
        glEnable(GL_BLEND);
        glBlendEquation(GL_FUNC_ADD);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glDrawArrays(GL_TRIANGLES, parts[i].start, end - parts[i].start);
        glDisable(GL_BLEND);
        glBindVertexArray(vertex_array);
    }
    draw_letters(rects, is_wide, w, h, letter, drawn->letters.size());
    return menu_button;
}

void draw_ghost(const Rect rects[2], const bool is_wide[2], int w, int h) {
    if (glide.ghost_left <= 0) return;
    drawn = &glide.ghost;
    draw_shapes(rects, is_wide, w, h);
    drawn = &text;
}

void draw_letters(const Rect rects[2], const bool is_wide[2], int w, int h, size_t from, size_t to) {
    static std::vector<float> corners;
    corners.clear();
    for (size_t number = from; number < to; number++) {
        const Letter &l = drawn->letters[number];
        if (l.box[1] <= l.box[0] || rects[l.lower].w <= 0 || l.top >= l.bottom) continue;
        const Rect r = own(rects[l.lower], is_wide[l.lower]);
        const float unit = r.h / HEIGHT, x0 = std::max(l.x + l.box[0], 0), x1 = std::min(l.x + l.box[1], WIDTH);
        for (int i : {0, 1, 2, 2, 1, 3}) {
            const float x = i & 1 ? x1 : x0, y = i & 2 ? l.bottom : l.top, seen = l.from < 0 ? x : l.box_at[i & 1];
            const float corner[] = {(r.x + (seen + l.move_x) * unit) / w * 2 - 1, 1 - (r.y + (y + l.move_y) * unit) / h * 2, 0, 0,
                                    x + columns, y, float(l.lower), x0 + columns + 0.5f, l.top + 0.5f, float(l.layer), -1};
            corners.insert(corners.end(), std::begin(corner), std::end(corner));
        }
    }
    for (size_t number = from; number < to; number++) {
        const Letter &l = drawn->letters[number];
        if (rects[l.lower].w <= 0) continue;
        const Rect r = own(rects[l.lower], is_wide[l.lower]);
        const float unit = r.h / HEIGHT, there = l.there, rise = (1 - there) * 1.5f + l.move_y;
        if (there <= 0) continue;
        /* A whole letter may go beyond its rows a little. */
        const float left = l.x + l.shift - CELL_BORDER;
        float x0 = std::max(left, 0.f), x1 = std::min(left + CELL, float(WIDTH + (l.x >= WIDTH - 8 ? columns : 0)));
        float y0 = l.top == l.y ? l.y - CELL_BORDER : l.top;
        float y1 = l.bottom == l.y + 16 ? l.y - CELL_BORDER + CELL : l.bottom;
        y0 = std::max(y0, 0.f);
        y1 = std::min(y1, float(HEIGHT));
        if (x0 >= x1 || y0 >= y1) continue;
        float cell_x = (l.glyph % 16) * CELL - left, cell_y = (l.glyph / 16) * CELL + CELL_BORDER - l.y;
        const auto &g = letters::font()[l.glyph];
        const float own_left = std::max(l.x + g.first, 0) + columns + 0.5f;
        const float own_right = std::max(own_left, std::min(l.x + g.first + g.columns, WIDTH + columns) + columns - 0.5f);
        for (int i : {0, 1, 2, 2, 1, 3}) {
            float x = i & 1 ? x1 : x0, y = i & 2 ? y1 : y0;
            const float pen = l.x + l.shift, seen = pen + (x - pen) * l.narrow, ink = l.from + columns + 0.5f;
            const bool typed = l.from >= 0;
            const float corner[] = {(r.x + (seen + l.move_x) * unit) / w * 2 - 1, 1 - (r.y + (y + rise) * unit) / h * 2,
                                    (cell_x + x) / (16 * CELL), (cell_y + y) / (font_rows * CELL),
                                    typed ? ink : x + columns, y, float(l.lower), typed ? ink : own_left, typed ? ink : own_right,
                                    typed && !l.covered ? -1.f : float(l.layer), there};
            corners.insert(corners.end(), std::begin(corner), std::end(corner));
        }
    }
    if (corners.empty()) return;
    glUseProgram(letter_program);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D_ARRAY, drawn->colors);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, font_texture);
    glBindVertexArray(letter_array);
    glBindBuffer(GL_ARRAY_BUFFER, letter_buffer);
    glBufferData(GL_ARRAY_BUFFER, corners.size() * sizeof(float), corners.data(), GL_STREAM_DRAW);
    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    glDrawArrays(GL_TRIANGLES, 0, corners.size() / 11);
    glDisable(GL_BLEND);
    glBindVertexArray(vertex_array);
}

void draw_maker(const Rect &r, int w, int h) {
    if (r.w <= 0) return;
    const float box[] = {44, 70, 212, 122};
    float unit = r.h / HEIGHT, y = r.y + (merged ? 14 * unit : 0);
    glUseProgram(smooth_program);
    glUniform4f(smooth_place_at, (r.x + box[0] * unit) / w * 2 - 1, 1 - (y + box[1] * unit) / h * 2,
                (r.x + box[2] * unit) / w * 2 - 1, 1 - (y + box[3] * unit) / h * 2);
    glUniform4fv(smooth_box_at, 1, box);
    glUniform1f(smooth_columns_at, columns);
    glUniform1f(smooth_light_at, std::max(title.splash, 0.01f));
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}

/* The menus' background, for instance, hides all that is not a shape itself. */
bool is_covered(int screen) {
    std::vector<const melonDS::GLRenderer::sShownShape *> list;
    for (const auto &s : text.shapes)
        if (s.Lower == screen && s.Kind == melonDS::GLRenderer::PICTURE && !s.Front && s.Alpha >= 1 && menus::whole(s.Picture))
            list.push_back(&s);
    for (const auto *first : list) {
        /* It repeats itself: those pieces lie side by side. */
        int area = 0;
        for (const auto *s : list)
            if (s->Order == first->Order)
                area += std::max(0, std::min<int>(s->Clip[2], WIDTH + columns) - std::max<int>(s->Clip[0], -columns)) *
                        std::max(0, std::min<int>(s->Clip[3], HEIGHT) - std::max<int>(s->Clip[1], 0));
        if (area >= (WIDTH + columns * 2) * HEIGHT) return true;
    }
    return false;
}

/* In front of all else. If only one screen can be seen, it is all of the display. */
void draw_circles(const Rect rects[2], const bool is_wide[2], int w, int h, const Rect *second) {
    for (int i = 0; i < 2; i++) {
        const auto &c = text.circles[i];
        if (!c.There) continue;
        Rect r = own(rects[i], is_wide[i]), part = rects[i];
        const Rect &other = rects[i ^ 1];
        if (second && i == LOWER && second->w > 0) r = own(*second, columns > 0);
        else if (merged && r.w <= 0) r = own(other, is_wide[i ^ 1]);
        if (r.w <= 0) continue;
        if (merged || other.w <= 0) part = {0, 0, float(w), float(h)};
        const float unit = r.h / HEIGHT;
        glEnable(GL_BLEND);
        glBlendEquation(GL_FUNC_ADD);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glUseProgram(circle_program);
        glUniform4f(circle_place_at, part.x / w * 2 - 1, 1 - part.y / h * 2, (part.x + part.w) / w * 2 - 1, 1 - (part.y + part.h) / h * 2);
        glUniform3f(circle_at, r.x + c.X * unit, h - r.y - c.Y * unit, c.Radius > 0 ? c.Radius * unit : -1);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisable(GL_BLEND);
    }
}

/* Where the lower screen is, or in the corner of the display if it is the only one there. */
void draw_taxi(const Rect rects[2], int w, int h) {
    if (taxi_light <= 0) return;
    Rect r = {0, 0, float(w), float(h)};
    if (!drawing_second && !merged && rects[UPPER].w > 0) {
        /* On the other display. */
        if (rects[LOWER].w <= 0) return;
        r = rects[LOWER];
    }
    /* The game's picture is no wider than 16:9. In one of 1920 x 1080 the car takes 180 x 180. */
    const float wide = std::min(r.w, r.h * 16 / 9), scale = std::min(wide / 1920, r.h / 1080), unit = 180 * scale / TAXI_WIDTH;
    const float right = r.x + (r.w + wide) / 2 - TAXI_AWAY * scale + (1.3f - TAXI_WIDTH / 2) * unit;
    const float bottom = r.y + r.h - TAXI_AWAY * scale + 0.06f * unit;
    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    glUseProgram(taxi_program);
    glUniform4f(taxi_place_at, (right - 3.9f * unit) / w * 2 - 1, 1 - (bottom - 1.55f * unit) / h * 2, right / w * 2 - 1, 1 - bottom / h * 2);
    glUniform1f(taxi_time_at, taxi_age / 60.f);
    glUniform1f(taxi_light_at, taxi_light);
    glUniform1f(taxi_dot_at, 1 / unit);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisable(GL_BLEND);
}

void draw_display(GLuint texture, int size, const Rect rects[2], const bool is_wide[2], int w, int h, const Rect *second = nullptr) {
    glViewport(0, 0, w, h);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    if (title.splash >= 0) {
        draw_maker(rects[UPPER], w, h);
        draw_title(rects, is_wide, w, h);
        return;
    }
    /* The DS's displays are white while they are off. */
    if (!started) return;
    const bool composed = pictures.world != 0;
    glUseProgram(program);
    if (composed) {
        const std::pair<GLenum, GLuint> all[] = {{GL_TEXTURE_2D_ARRAY, compared.rare}, {GL_TEXTURE_2D, pictures.world},
                                                 {GL_TEXTURE_2D, strip}, {GL_TEXTURE_2D_ARRAY, cells.texture},
                                                 {GL_TEXTURE_2D_ARRAY, compared.found}};
        for (int i = 0; i < 5; i++) {
            glActiveTexture(GL_TEXTURE1 + i);
            glBindTexture(all[i].first, all[i].second);
        }
        glActiveTexture(GL_TEXTURE0);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_FALSE);
    }
    if (merged) {
        glEnable(GL_BLEND);
        glBlendEquation(GL_MAX);
    }
    Rect menu_button;
    if (split > 0 && !second) {
        /* One after the other, each in its part of the display. */
        for (int i = 0; i < 2; i++) {
            const Rect &limit = limits[i];
            if (limit.w <= 0) continue;
            glEnable(GL_SCISSOR_TEST);
            glScissor(limit.x, h - limit.y - limit.h, limit.w, limit.h);
            Rect one[2];
            one[i] = rects[i];
            if (!covered[i]) {
                if (composed) glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_FALSE);
                if (composed) draw_composed(one[i], i, w, h, is_wide[i]);
                else {
                    glUseProgram(program);
                    draw_screen(one[i], i, w, h, size, is_wide[i]);
                }
            }
            glBlendEquation(GL_FUNC_ADD);
            glDisable(GL_BLEND);
            glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            const Rect button = draw_shapes(one, is_wide, w, h);
            if (button.w > 0) menu_button = button;
            draw_ghost(one, is_wide, w, h);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        }
        glDisable(GL_SCISSOR_TEST);
    } else {
        for (int i = 0; i < 2; i++) {
            if (covered[i] && !merged) continue;
            if (i == UPPER && sky_upper()) draw_sky(rects[i], w, h);
            else if (composed && second && i == LOWER && second->w > 0) draw_composed(*second, i, w, h, columns > 0);
            else if (composed) draw_composed(rects[i], i, w, h, is_wide[i]);
            else draw_screen(rects[i], i, w, h, size, is_wide[i]);
        }
        glBlendEquation(GL_FUNC_ADD);
        glDisable(GL_BLEND);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        menu_button = draw_shapes(rects, is_wide, w, h);
        draw_ghost(rects, is_wide, w, h);
    }
    {
        std::lock_guard<std::mutex> hold(lock);
        (drawing_second ? second_button : button_place) = menu_button;
    }
    draw_title(rects, is_wide, w, h);
    draw_circles(rects, is_wide, w, h, second);
}

/* The world on the lower screen has no borders: it is as high as the display, and as much of it is seen as is there. */
Rect fill_with_world(int w, int h) {
    if (world != LOWER || !pictures.world || h <= 0) return {};
    const float all = WIDTH + columns * 2, unit = std::max(float(h) / HEIGHT, w / all);
    return {roundf((w - all * unit) / 2), roundf((h - HEIGHT * unit) / 2), all * unit, HEIGHT * unit};
}

#ifdef __ANDROID__
EGLSurface make_second(EGLDisplay display) {
    EGLint id = 0, count = 0;
    eglQueryContext(display, eglGetCurrentContext(), EGL_CONFIG_ID, &id);
    const EGLint wanted[] = {EGL_CONFIG_ID, id, EGL_NONE};
    EGLConfig config;
    if (!eglChooseConfig(display, wanted, &config, 1, &count) || !count) return EGL_NO_SURFACE;
    return eglCreateWindowSurface(display, config, second_window, nullptr);
}

void draw_second(GLuint texture, int size) {
    std::lock_guard<std::mutex> hold(second_lock);
    EGLDisplay display = eglGetCurrentDisplay();
    if (second_changed) {
        second_changed = false;
        if (second_surface != EGL_NO_SURFACE) eglDestroySurface(display, second_surface);
        second_surface = second_window ? make_second(display) : EGL_NO_SURFACE;
    }
    if (second_surface == EGL_NO_SURFACE || !second_window) return;
    Rect rects[2];
    if (layout == DUAL) rects[LOWER] = fit(0, 0, second_width, second_height);
    const Rect whole = layout == DUAL && !merged && title.splash < 0 ? fill_with_world(second_width, second_height) : Rect{};
    /* What is in front of the world is at the display's lower edge: the bubbles come out of it. */
    if (whole.w > 0) rects[LOWER].y = second_height - rects[LOWER].h;
    {
        std::lock_guard<std::mutex> both(lock);
        second_places[UPPER] = rects[UPPER];
        second_places[LOWER] = rects[LOWER];
        second_world = whole;
    }
    EGLSurface draw = eglGetCurrentSurface(EGL_DRAW), read = eglGetCurrentSurface(EGL_READ);
    EGLContext context = eglGetCurrentContext();
    if (eglMakeCurrent(display, second_surface, second_surface, context)) {
        /* Only the main display sets the pace. */
        eglSwapInterval(display, 0);
        const bool never[2] = {};
        drawing_second = true;
        draw_display(texture, size, rects, never, second_width, second_height, &whole);
        if (unseen) {
            glClearColor(0, 0, 0, 1);
            glClear(GL_COLOR_BUFFER_BIT);
        }
        if (layout == DUAL) draw_taxi(rects, second_width, second_height);
        drawing_second = false;
        eglSwapBuffers(display, second_surface);
    }
    eglMakeCurrent(display, draw, read, context);
}
#endif

/* The border and screenshots go by the place of the picture, the second display by the layout. */
void tell_app(int w, int h) {
    float left = w, top = h, right = 0, bottom = 0;
    for (const Rect &r : places) {
        if (r.w <= 0) continue;
        left = std::min(left, std::max(r.x, 0.f));
        top = std::min(top, std::max(r.y, 0.f));
        right = std::max(right, std::min(r.x + r.w, float(w)));
        bottom = std::max(bottom, std::min(r.y + r.h, float(h)));
    }
    if (merged || split > 0 || right <= left) {
        left = top = 0;
        right = w;
        bottom = h;
    }
    if (layout == told_layout && left == shown.x && top == shown.y && right == shown.w && bottom == shown.h) return;
    told_layout = layout;
    shown = {left, top, right, bottom};
#ifdef __ANDROID__
    JNIEnv *java = env();
    jmethodID method = java->GetStaticMethodID(activity, "onLayout", "(ZFFFF)V");
    java->CallStaticVoidMethod(activity, method, jboolean(layout == DUAL), left / w, top / h, right / w, bottom / h);
#endif
}

/* Where the game has its button for the menu. */
constexpr Point BUTTON{243, 7};

/* The lines of the menu's page that have the designs. */
constexpr int DESIGNS_TOP = 104, DESIGNS_BOTTOM = 184;
/* The middle of the first one in each of the two rows, and how far it is to the next. */
constexpr Point DESIGN[] = {{40, 124}, {56, 164}};
constexpr int NEXT_DESIGN = 56;
/* Above this line is only the pattern and the tabs, on which nothing can be put. */
constexpr int PAGE_TOP = 16;
/* Of all the pattern the game only takes the lower left corner of the DS's screen for it. */
constexpr Point DROP{6, 187};

/* Whether the pattern is to be seen there on the DS's screen: around the page, which has round corners, and its tabs. */
bool beside_page(float x, float y) {
    constexpr float LEFT = 1, TOP = PAGE_TOP, RIGHT = 255, BOTTOM = 190, ROUND = 24, TABS = 50;
    if (y < TOP) return x < TABS;
    const float across = std::max({LEFT + ROUND - x, x - (RIGHT - ROUND), 0.f}), down = std::max({TOP + ROUND - y, y - (BOTTOM - ROUND), 0.f});
    return across * across + down * down > ROUND * ROUND;
}

/* goes_on: the picture does so there, beside the DS's own. */
void hold_stylus(const Rect &r, float x, float y, bool goes_on) {
    if (on_button) {
        finger_at = BUTTON;
        return;
    }
    const float across = (x - r.x) * WIDTH / r.w, down = (y - r.y) * HEIGHT / r.h;
    const bool inside = across >= 0 && across < WIDTH && down >= 0 && down < HEIGHT;
    on_pattern = inside ? beside_page(across, down) : goes_on;
    finger_at = {std::clamp(int(on_world ? across : typing::column(across, down)), 0, WIDTH - 1), std::clamp(int(down), 0, HEIGHT - 1)};
}

/* Whether there is something in front of the world on the lower screen, like a bubble or a button. */
bool in_front(float x, float y) {
    for (const auto &s : text.shapes)
        if (s.Lower && x >= s.Clip[0] && x < s.Clip[2] && y >= s.Clip[1] && y < s.Clip[3]) return true;
    for (const Letter &l : text.letters)
        if (l.lower && x >= l.x - 2 && x < l.x + 12 && y >= l.top && y < l.bottom) return true;
    return false;
}

void lift() {
    finger_down = finger_lifted = false;
    finger_away = keyboard ? KEY_FRAMES : 0;
}

void move_finger(bool second, int id, bool down, float x, float y) {
    if (second) id += 100;
    std::lock_guard<std::mutex> hold(lock);
    const Rect *rects = second ? second_places : places;
    const bool goes_on = !second && wide[LOWER] && limits[LOWER].has(x, y);
    const Rect &button = second ? second_button : button_place;
    if (down && active_finger < 0 && !keyboard && button.w > 0) {
        const float unit = button.h / (16 + ROOM * 2), wide_as = (FEATHER + ROOM) * unit;
        static_assert(FEATHER > 24);
        if (Rect{button.x - wide_as, button.y, wide_as, button.h}.has(x, y)) {
            if (!std::exchange(feather_finger, true)) save_wanted = true;
            return;
        }
    }
    if (!down) feather_finger = false;
    if (id == active_finger) {
        if (!keys_waiting.empty()) {
            if (down) return;
            active_finger = -1;
            key_held = false;
            return;
        }
        if (down) hold_stylus(on_world ? own(second_world, columns > 0) : own(rects[LOWER], !second && wide[LOWER]), x, y, goes_on);
        else {
            active_finger = -1;
            pattern_frames = -1;
            if (on_design && designs && (on_pattern || finger_at.y < PAGE_TOP)) {
                /* The last of its way. */
                finger_at = DROP;
                finger_seen = 0;
                finger_least = DROP_FRAMES;
            }
            on_design = false;
            if (finger_seen >= finger_least) lift();
            else finger_lifted = true;
        }
    } else if (down && (active_finger < 0 || keyboard) && (rects[LOWER].has(x, y) || (menu && goes_on) || (second && (second_world.has(x, y) || second_button.has(x, y)))) &&
               (second || limits[LOWER].has(x, y))) {
        active_finger = id;
        const Rect &r = rects[LOWER];
        if (keyboard && (finger_down || finger_away > 0 || !keys_waiting.empty())) {
            const Point last = finger_at;
            hold_stylus(own(r, !second && wide[LOWER]), x, y, goes_on);
            keys_waiting.push_back(finger_at);
            finger_at = last;
            key_held = finger_lifted = true;
            return;
        }
        on_world = second && second_world.w > 0 && !in_front((x - r.x) * WIDTH / r.w, (y - r.y) * HEIGHT / r.h);
        on_button = (second ? second_button : button_place).has(x, y);
        finger_down = true;
        finger_seen = 0;
        finger_least = keyboard ? KEY_FRAMES : TAP_FRAMES;
        finger_rests = 0;
        finger_lifted = false;
        hold_stylus(on_world ? own(second_world, columns > 0) : own(rects[LOWER], !second && wide[LOWER]), x, y, goes_on);
        on_design = designs && !on_world && !on_button && !on_pattern && finger_at.y >= DESIGNS_TOP && finger_at.y < DESIGNS_BOTTOM;
        if (on_design) {
            /* The one that is next to the finger. */
            const Point &row = DESIGN[finger_at.y >= (DESIGNS_TOP + DESIGNS_BOTTOM) / 2];
            finger_first = {row.x + std::clamp((finger_at.x - row.x + NEXT_DESIGN / 2) / NEXT_DESIGN, 0, 3) * NEXT_DESIGN, row.y};
            finger_rests = REST_FRAMES;
        }
        pattern_frames = menu && !on_world && !on_button && on_pattern ? 0 : -1;
        if (!pattern_frames) finger_down = false; /* there is nothing for the stylus */
    }
}
}

/* The app draws them in the shapes of its own font, as wide as the game's. */
void make_shapes() {
#ifdef __ANDROID__
    JNIEnv *java = env();
    java->CallStaticVoidMethod(activity, java->GetStaticMethodID(activity, "drawShapes", "()V"));
    if (java->ExceptionCheck()) {
        java->ExceptionDescribe();
        java->ExceptionClear();
        return;
    }
    if (shape_pixels.empty()) return;
    shape_program = compile(SHAPE_FRAGMENT, SHAPE_VERTEX);
    if (!shape_program) return;
    glUseProgram(shape_program);
    glUniform1i(glGetUniformLocation(shape_program, "colors"), 1);
    glGenTextures(1, &shape_texture);
    glBindTexture(GL_TEXTURE_2D, shape_texture);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, shape_width, shape_height, 0, GL_RGBA, GL_UNSIGNED_BYTE, shape_pixels.data());
    glGenerateMipmap(GL_TEXTURE_2D);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 3);
    for (GLenum side : {GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T}) glTexParameteri(GL_TEXTURE_2D, side, GL_CLAMP_TO_EDGE);
    shape_pixels = {};
    glGenBuffers(1, &shape_buffer);
    glGenVertexArrays(1, &shape_array);
    glBindVertexArray(shape_array);
    glBindBuffer(GL_ARRAY_BUFFER, shape_buffer);
    const int sizes[] = {2, 2, 3, 3, 3, 3, 4, 2};
    for (size_t i = 0, at = 0; i < std::size(sizes); at += sizes[i++]) {
        glEnableVertexAttribArray(i);
        glVertexAttribPointer(i, sizes[i], GL_FLOAT, GL_FALSE, 22 * sizeof(float), reinterpret_cast<void *>(at * sizeof(float)));
    }
    glBindVertexArray(0);
#endif
}

void make_font() {
#ifdef __ANDROID__
    const auto &font = letters::font();
    if (font.empty()) return;
    JNIEnv *java = env();
    std::vector<jint> codes;
    for (const auto &g : font) codes.push_back((g.ink ? g.code : ' ') | g.style << 16);
    font_rows = (codes.size() + 15) / 16;
    jintArray list = java->NewIntArray(codes.size());
    java->SetIntArrayRegion(list, 0, codes.size(), codes.data());
    java->CallStaticVoidMethod(activity, java->GetStaticMethodID(activity, "drawFont", "([I)V"), list);
    java->DeleteLocalRef(list);
    if (java->ExceptionCheck()) {
        /* The game's own letters do, too. */
        java->ExceptionDescribe();
        java->ExceptionClear();
        return;
    }
    if (font_pixels.empty()) return;
    letter_program = compile(LETTER, LETTER_VERTEX);
    if (!letter_program) return;
    glUseProgram(letter_program);
    glUniform1i(glGetUniformLocation(letter_program, "colors"), 1);
    glGenTextures(1, &font_texture);
    glBindTexture(GL_TEXTURE_2D, font_texture);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, font_width, font_height, 0, GL_RED, GL_UNSIGNED_BYTE, font_pixels.data());
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glGenerateMipmap(GL_TEXTURE_2D);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
    font_pixels = {};
    glGenBuffers(1, &letter_buffer);
    glGenVertexArrays(1, &letter_array);
    glBindVertexArray(letter_array);
    glBindBuffer(GL_ARRAY_BUFFER, letter_buffer);
    const int sizes[] = {2, 2, 3, 4};
    for (size_t i = 0, at = 0; i < 4; at += sizes[i++]) {
        glEnableVertexAttribArray(i);
        glVertexAttribPointer(i, sizes[i], GL_FLOAT, GL_FALSE, 11 * sizeof(float), reinterpret_cast<void *>(at * sizeof(float)));
    }
    glBindVertexArray(0);
#endif
}

bool has_font() { return letter_array != 0; }
bool has_shapes() { return shape_array != 0; }

bool start(const char *home) {
    make_font();
    make_shapes();
    settings = std::string(home) + "/layout.txt";
    if (FILE *file = fopen(settings.c_str(), "r")) {
        int a = 0;
        if (fscanf(file, "%d", &a) == 1 && a >= 0 && a < LAYOUTS) layout = a;
        fclose(file);
    }
    program = compile(SCREEN);
    if (!program) return false;
    place_at = glGetUniformLocation(program, "place");
    layer_at = glGetUniformLocation(program, "layer");
    part_at = glGetUniformLocation(program, "part");
    size_at = glGetUniformLocation(program, "size");
    scale_at = glGetUniformLocation(program, "scale");
    lines.start(LINES);
    cells.program = compile(LOOK);
    plain.start(PLAIN);
    outlines.start(OUTLINES);
    clouds.start(CLOUDS);
    compare.start(COMPARE);
    the_world.start(WORLD);
    shades.start();
    if (!can_compose()) return false;
    soft_sky.start();
    sky_strip.start();
    circle_program = compile(CIRCLE);
    circle_place_at = glGetUniformLocation(circle_program, "place");
    circle_at = glGetUniformLocation(circle_program, "circle");
    taxi_program = compile(TAXI);
    taxi_place_at = glGetUniformLocation(taxi_program, "place");
    taxi_time_at = glGetUniformLocation(taxi_program, "time");
    taxi_light_at = glGetUniformLocation(taxi_program, "light");
    taxi_dot_at = glGetUniformLocation(taxi_program, "dot_size");
    sky_program = compile(SKY);
    sky_place_at = glGetUniformLocation(sky_program, "place");
    sky_light_at = glGetUniformLocation(sky_program, "light");
    glUseProgram(sky_program);
    glUniform1i(glGetUniformLocation(sky_program, "sky"), 3);
    glUseProgram(cells.program);
    glUniform1i(glGetUniformLocation(cells.program, "sky"), 3);
    glUniform4f(glGetUniformLocation(cells.program, "place"), -1, -1, 1, 1);
    glGenVertexArrays(1, &vertex_array);
    art_program = compile(PICTURE);
    smooth_program = compile(SMOOTH);
    if (!art_program || !smooth_program) return true;
    art_place_at = glGetUniformLocation(art_program, "place");
    art_box_at = glGetUniformLocation(art_program, "box");
    art_age_at = glGetUniformLocation(art_program, "age");
    art_light_at = glGetUniformLocation(art_program, "light");
    glUseProgram(art_program);
    glUniform1i(glGetUniformLocation(art_program, "own"), 1);
    smooth_place_at = glGetUniformLocation(smooth_program, "place");
    smooth_box_at = glGetUniformLocation(smooth_program, "box");
    smooth_columns_at = glGetUniformLocation(smooth_program, "columns");
    smooth_light_at = glGetUniformLocation(smooth_program, "light");
    for (Picture &art : arts) {
        if (art.pixels.empty()) continue;
        glGenTextures(1, &art.texture);
        glBindTexture(GL_TEXTURE_2D, art.texture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, art.width, art.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, art.pixels.data());
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        art.pixels = {};
    }
    return true;
}

bool battery_low() { return low_battery; }


bool has(Art art) { return arts[art].texture != 0; }

bool fetch_clipboard(std::string &text) {
#ifdef __ANDROID__
    JNIEnv *java = env();
    static jmethodID method = java->GetStaticMethodID(activity, "newClip", "()[B");
    auto bytes = static_cast<jbyteArray>(java->CallStaticObjectMethod(activity, method));
    if (!bytes) return false;
    text.resize(java->GetArrayLength(bytes));
    java->GetByteArrayRegion(bytes, 0, jsize(text.size()), reinterpret_cast<jbyte *>(text.data()));
    java->DeleteLocalRef(bytes);
    return true;
#else
    return false;
#endif
}

void put_clipboard(const std::string &text) {
#ifdef __ANDROID__
    JNIEnv *java = env();
    static jmethodID method = java->GetStaticMethodID(activity, "copyText", "([B)V");
    jbyteArray bytes = java->NewByteArray(jsize(text.size()));
    java->SetByteArrayRegion(bytes, 0, jsize(text.size()), reinterpret_cast<const jbyte *>(text.data()));
    java->CallStaticVoidMethod(activity, method, bytes);
    java->DeleteLocalRef(bytes);
#endif
}

void cover(bool now) { unseen = now; }

bool upper_shown() { return upper_visible; }

bool corners() { return world >= 0 && wide[world] && !merged; }

int corner_columns() {
    /* Only a part of it is seen in its half. */
    if (split > 0 && world == UPPER && places[UPPER].h > 0) return int(shown_width / 4 * HEIGHT / places[UPPER].h) - WIDTH / 2;
    return columns;
}

void draw_loading(int width, int height) {
    if (second_display() && layout == DUAL) return;
    static const Rect none[2];
    taxi_light = std::min(taxi_light + TAXI_COMES, 1.f);
    taxi_age++;
    glBindVertexArray(vertex_array);
    glViewport(0, 0, width, height);
    draw_taxi(none, width, height);
}

bool lower_alone() { return world == LOWER && !upper_visible && started && !merged; }

int margin(int width, int height) {
    if (layout != WIDE && layout != DUAL) return 0;
    return std::clamp((HEIGHT * width / height - WIDTH + 1) / 2, 0, MARGIN);
}

void draw(const Pictures &now_shown, int size, int margin, const Shown &now, const Title &title_now, Text text_now, int width, int height) {
    {
        std::lock_guard<std::mutex> hold(lock);
        columns = margin;
        pictures = now_shown;
        /* Not for a single picture while the game changes over. */
        if (now == before) {
            if (now.world >= 0) world = now.world;
            if (!now.upper_dark || !now.lower_dark) {
                started = true;
                alone = now.upper_dark ? LOWER : now.lower_dark ? UPPER : -1;
            }
        }
        before = now;
        title = title_now;
        text = std::move(text_now);
        if (!text.still) {
            flow.update(text.letters);
            glide.update(text);
        }
        keyboard = typing::lay_out(text);
        if (keyboard)
            for (Letter &l : text.letters) l.there = 1;
        if (!arts[SPLASH].texture) title.splash = -1;
        shown_width = width;
        update_split(width, height);
        arrange(width, height, places);
        upper_visible = places[UPPER].w > 0 && !merged;
    }
    if (title_now.splash >= 0) welcoming = true;
    else if (welcoming || now.world >= 0) welcomed = true;
    const auto &circle = text.circles[LOWER];
    black_for = welcomed && (unseen || now.loading || (circle.There && circle.Radius <= 0)) ? black_for + 1 : 0;
    taxi_light = std::clamp(taxi_light + (black_for > TAXI_WAITS ? TAXI_COMES : -TAXI_GOES), 0.f, 1.f);
    taxi_age = taxi_light > 0 ? taxi_age + 1 : 0;
    world_size = size;
    int highest = height;
#ifdef __ANDROID__
    highest = std::max(highest, second_height);
#endif
    menus::set_scale(float(highest) / HEIGHT);
    const GLuint texture = pictures.picture;
    tell_app(width, height);
    glBindVertexArray(vertex_array);
    glActiveTexture(GL_TEXTURE0);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    for (GLenum state : {GL_DEPTH_TEST, GL_STENCIL_TEST, GL_SCISSOR_TEST, GL_BLEND, GL_CULL_FACE}) glDisable(state);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    for (int i = 0; i < 2; i++) covered[i] = is_covered(i);
    if (pictures.world) {
        /* On the small displays of slow handhelds what CLOUDS does is enough. */
        const GLuint whole = pictures.sky;
        if (whole && columns > 0 && (sky_upper() || height > 700)) pictures.sky = soft_sky.draw(whole, sky_upper() ? 0 : HEIGHT - 136);
        /* There is one moon. With two displays the sky is on the upper one, as on the DS. */
        const bool above = world == LOWER && layout == DUAL && second_display();
        if (whole) strip = sky_strip.draw(pictures.sky, whole, !sky_upper() && !(places[UPPER].w > 0 && !merged), above, std::clamp(int(lrintf(height / float(HEIGHT))), 1, 5));
        cells.draw((WIDTH + columns * 2 + CELL_SIDE - 1) / CELL_SIDE, HEIGHT / CELL_SIDE, 3);
        const bool lower = (places[LOWER].w > 0 || second_display()) && (merged || !covered[LOWER]);
        const bool upper = places[UPPER].w > 0 && !sky_upper() && (merged || !covered[UPPER]);
        const bool wanted[] = {upper, lower};
        compared.draw(wanted);
    }
#ifdef __ANDROID__
    draw_second(texture, size);
#endif
    draw_display(texture, size, places, wide, width, height);
    draw_taxi(places, width, height);
    /* The next picture is drawn into some of them. */
    for (int i = 5; i >= 0; i--) {
        glActiveTexture(GL_TEXTURE0 + i);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
    }
}

void next_layout() {
    /* Without a second display DUAL looks like WIDE. */
    if (!second_display() && layout == WIDE) layout = BIG_SMALL;
    else layout = (layout + 1) % LAYOUTS;
    save_settings();
}

void show_menu(bool now, bool its_designs) {
    std::lock_guard<std::mutex> hold(lock);
    menu = now;
    designs = its_designs;
}

bool pattern_held() {
    std::lock_guard<std::mutex> hold(lock);
    if (pattern_frames < 0) return false;
    if (!menu || !on_pattern) {
        pattern_frames = -1;
        return false;
    }
    return ++pattern_frames == HOLD_FRAMES;
}

bool save_pressed() {
    std::lock_guard<std::mutex> hold(lock);
    return std::exchange(save_wanted, false);
}

bool touching(Point &at) {
    std::lock_guard<std::mutex> hold(lock);
    if (!finger_down) {
        if (finger_away > 0) finger_away--;
        else if (!keys_waiting.empty()) {
            finger_at = keys_waiting.front();
            keys_waiting.erase(keys_waiting.begin());
            on_world = on_button = on_design = false;
            finger_down = true;
            finger_seen = finger_rests = 0;
            finger_least = KEY_FRAMES;
            finger_lifted = !keys_waiting.empty() || !key_held;
        }
        if (!finger_down) return false;
    }
    if (finger_rests > 0) {
        finger_rests--;
        at = finger_first;
        return true;
    }
    at = finger_at;
    if (finger_seen < finger_least) finger_seen++;
    if (finger_lifted && finger_seen >= finger_least) lift();
    return true;
}

void finger(int id, bool down, int x, int y) { move_finger(false, id, down, x, y); }

#ifdef __ANDROID__
#define JNI(name) Java_org_emugo_port_wildworld_WildWorldActivity_##name
extern "C" {
JNIEXPORT void JNICALL JNI(nativeInit)(JNIEnv *java, jclass cls) {
    java->GetJavaVM(&vm);
    activity = static_cast<jclass>(java->NewGlobalRef(cls));
}

JNIEXPORT void JNICALL JNI(nativeArt)(JNIEnv *java, jclass, jint kind, jobject pixels, jint w, jint h, jfloat unit) {
    auto data = static_cast<const unsigned char *>(java->GetDirectBufferAddress(pixels));
    arts[kind] = {{data, data + w * h * 4}, w, h, w / unit, h / unit, 0};
}

JNIEXPORT void JNICALL JNI(nativeFont)(JNIEnv *java, jclass, jobject pixels, jint w, jint h, jfloatArray shapes) {
    auto data = static_cast<const unsigned char *>(java->GetDirectBufferAddress(pixels));
    std::vector<letters::Shape> list(java->GetArrayLength(shapes) / 3);
    java->GetFloatArrayRegion(shapes, 0, list.size() * 3, reinterpret_cast<jfloat *>(list.data()));
    letters::set_shapes(std::move(list));
    font_pixels.assign(data, data + w * h);
    font_width = w;
    font_height = h;
}

/* cells: where each of them is in the picture, of its width and height. */
JNIEXPORT void JNICALL JNI(nativeShapes)(JNIEnv *java, jclass, jobject pixels, jint w, jint h, jfloatArray cells) {
    if (java->GetArrayLength(cells) != shapes::KINDS * 4) return;
    java->GetFloatArrayRegion(cells, 0, shapes::KINDS * 4, reinterpret_cast<jfloat *>(shape_cells));
    auto from = static_cast<const uint8_t *>(java->GetDirectBufferAddress(pixels));
    shape_pixels.assign(from, from + size_t(w) * h * 4);
    shape_width = w;
    shape_height = h;
}

/* The files in assets/ui, or for items those in assets/icons. */
JNIEXPORT jobjectArray JNICALL JNI(nativePictures)(JNIEnv *java, jclass, jboolean items) {
    const std::vector<std::string> names = items ? icons::names() : signs::names();
    jobjectArray out = java->NewObjectArray(names.size(), java->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < names.size(); i++) {
        jstring name = java->NewStringUTF(names[i].c_str());
        java->SetObjectArrayElement(out, i, name);
        java->DeleteLocalRef(name);
    }
    return out;
}

JNIEXPORT void JNICALL JNI(nativePicture)(JNIEnv *java, jclass, jboolean item, jstring name, jobject pixels, jint w, jint h) {
    const char *text = java->GetStringUTFChars(name, nullptr);
    (item ? icons::add : signs::add)(text, static_cast<const uint8_t *>(java->GetDirectBufferAddress(pixels)), w, h);
    java->ReleaseStringUTFChars(name, text);
}

JNIEXPORT void JNICALL JNI(nativeBattery)(JNIEnv *, jclass, jboolean low) { low_battery = low; }

JNIEXPORT void JNICALL JNI(nativeSecondDisplay)(JNIEnv *, jclass, jboolean there) { has_second = there; }

JNIEXPORT void JNICALL JNI(nativeSecondSurface)(JNIEnv *java, jclass, jobject surface, jint w, jint h) {
    std::lock_guard<std::mutex> hold(second_lock);
    if (second_window) ANativeWindow_release(second_window);
    second_window = surface ? ANativeWindow_fromSurface(java, surface) : nullptr;
    second_width = w;
    second_height = h;
    second_changed = true;
}

JNIEXPORT void JNICALL JNI(nativeSecondTouch)(JNIEnv *, jclass, jint id, jboolean down, jfloat x, jfloat y) {
    move_finger(true, id, down, x, y);
}
}
#endif
}

void port_touch(int finger, bool down, int x, int y) { screens::finger(finger, down, x, y); }
