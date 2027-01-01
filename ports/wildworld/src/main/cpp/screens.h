/* Where the two screens of the DS are shown, and which place on them a finger touches. */
#pragma once
#include <GLES3/gl32.h>

#include <atomic>
#include <string>
#include <vector>

#include "GPU_OpenGL.h"

namespace screens {
constexpr int WIDTH = 256, HEIGHT = 192;
constexpr int MARGIN = 43; /* makes 16:9 */

struct Point {
    int x, y;
};

/* What the game shows right now. */
struct Shown {
    int world; /* the screen with the 3D world, 0 for the upper one, or -1 if there is none */
    bool upper_dark, lower_dark;
    bool loading = false; /* the lower one has been left black */
    bool operator==(const Shown &) const = default;
};

/* What the app draws itself at the start and on the title screen, in a better quality. */
enum Art { LOGO, COPYRIGHT, TOUCH, SPLASH, DELUXE, ARTS };
struct Title {
    bool logo = false;
    GLuint own = 0;     /* the game's logo, whose dots say how it leaves */
    int age = 0;        /* of the logo, in pictures of the game */
    int text = 0;       /* "touch the screen", 1: below the logo, 2: in the corner */
    float text_light = 0;
    float splash = -1;  /* how bright the first screen is, or -1 */
};
/* The game's letters, drawn anew: their places, and what they look like there in the DS's own pixels. */
constexpr int WHITE = -2, INK = -3;
struct Letter {
    int x, y, top, bottom, glyph;
    bool lower;
    float shift;
    int layer; /* of the colors, or WHITE or INK */
    int order; /* as that of the shapes: those with a lower one are in front of it */
    float there = 1; /* how much of it is seen yet */
    float move_x = 0, move_y = 0; /* it is shown so far from there, on its way */
    int box[2] = {}; /* the columns of what is selected, from x on, with its first letter */
    /* Only for what is typed, see typing.h: */
    float narrow = 1;
    float box_at[2] = {}; /* where that box is seen */
    int from = -1;        /* the column that has its color */
    bool covered = false; /* there is something in front of it */
};
struct Text {
    std::vector<Letter> letters;
    std::vector<melonDS::GLRenderer::sShownShape> shapes; /* the hindmost first */
    std::vector<std::pair<float, float>> moves; /* how far from there each of them is shown, if there are any */
    GLuint colors = 0;
    bool still = false; /* its letters are all there at once and stay where they are */
    melonDS::GLRenderer::sCircle circles[2]; /* on the upper and on the lower screen */
};
bool has_font();
bool has_shapes();
/* As Android sees it, and while it is not being charged. */
bool battery_low();
bool has(Art art);
/* For clipboard.h. */
bool fetch_clipboard(std::string &text);
void put_clipboard(const std::string &text);
/* The second display stays black while something is only tried. The caller covers the main one. */
void cover(bool now);
/* The taxi alone, while the game stands still for a moment. */
void draw_loading(int width, int height);
/* The screen that has the logo on the DS is shown. */
bool upper_shown();
/* The upper screen is not on any display. */
bool lower_alone();
/* The world has the whole width of the display, so what is in the corners of its screen moves to those. */
bool corners();
/* How far to the right of the DS's own corner that is, in its columns. */
int corner_columns();

/* On the game's thread, once OpenGL is there. home: a folder of this device's own. */
bool start(const char *home);
/* The pictures that the display's is made of. Without a world: both screens are done, and picture has them as layers 0
 * and 1. Else see melonDS::GLRenderer::Split. */
struct Pictures {
    GLuint picture = 0, world = 0, sky = 0;
    /* The upper screen shows nothing else than the sky, which is there for the whole width: times this light, plus that. */
    bool only_sky = false;
    float light = 1, more = 0;
    /* The moon's middle in the sky's picture. */
    bool moon = false;
    float moon_x = 0, moon_y = 0;
    /* The sky without what is a sprite, and whether there are some besides the moon: fireworks. */
    GLuint plain_sky = 0;
    std::array<float, 4> lights{};
    uint32_t sky_number = 0; // another one with each change
    melonDS::WorldShade shade; // the shadows of all who walk
};
/* Draws both screens. size: how many pixels the pictures of finished screens have per pixel of the DS.
 * margin: the columns on each side beside the DS's own picture. */
void draw(const Pictures &pictures, int size, int margin, const Shown &shown, const Title &title, Text text, int width, int height);
/* How many such columns the layout can show on a display of this size. */
int margin(int width, int height);

void next_layout();

/* The stylus on the lower screen while a finger is on it. */
bool touching(Point &at);
/* Whether the menu with one's things is there, and shows one's designs. One that is dropped on the pattern behind the menu
 * becomes that pattern. */
void show_menu(bool now, bool designs);
/* Whether a finger has been on that pattern for so long now that the first one is wanted again: once each time. */
bool pattern_held();
/* Once after the feather was pressed, which asks whether to save. */
bool save_pressed();

/* From the app's thread. */
void finger(int id, bool down, int x, int y);
}
