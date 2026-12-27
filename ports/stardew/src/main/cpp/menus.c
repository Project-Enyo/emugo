/* Gives the menus the shape they have on consoles: no Exit in the title screen and in the pause
 * menu, as EmuGo!'s game menu closes the game, and nothing about windows, resolution and vertical
 * sync. Text fields always open the game's own on-screen keyboard, also for a finger.
 *
 * The changes are made to the methods' code (IL) in memory; the player's files stay as they are.
 * Each place is found by its instructions. In an unknown version what is not found stays. */
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include "dotnet.h"
#include "stardew.h"

#define ANY 256 /* one byte of a token */
#define TOKEN ANY, ANY, ANY, ANY
#define MENUS "StardewValley.Menus"
#define FIND(from, ...) find(from, (const uint16_t[]){__VA_ARGS__}, sizeof((uint16_t[]){__VA_ARGS__}) / 2)

/* The method being changed. */
static unsigned char *code, *end;

static bool open_method(MonoImage *game, const char *type, const char *name, int parameters) {
    size_t size = 0;
    code = port_method_code(game, MENUS, type, name, parameters, &size);
    end = code + size;
    return code != NULL;
}

static unsigned char *find(unsigned char *from, const uint16_t *pattern, size_t length) {
    for (; from && from + length <= end; from++) {
        size_t i = 0;
        while (i < length && (pattern[i] == ANY || pattern[i] == from[i])) i++;
        if (i == length) return from;
    }
    return NULL;
}

static void missing(const char *what) { fprintf(stderr, "Unknown version: %s stays\n", what); }

/* The window button moves off the screen: "- 36 - 16" becomes "- 36 + 100". */
static void hide_window_button(void) {
    unsigned char *at = FIND(code, 0x1f, 36, 0x59, 0x1f, 16, 0x59);
    if (!at) missing("the window button");
    for (; at; at = FIND(at + 1, 0x1f, 36, 0x59, 0x1f, 16, 0x59)) at[4] = (unsigned char)-100;
}

static void title(MonoImage *game) {
    if (open_method(game, "TitleMenu", ".ctor", 0)) {
        hide_window_button();
        /* rightNeighborID = 81112 of the sound button: nowhere (-1) */
        unsigned char *at = FIND(code, 0x20, 0xd8, 0x3c, 0x01, 0x00, 0x7d);
        if (at) memset(at + 1, 0xff, 4);
    }
    if (open_method(game, "TitleMenu", "update", 1)) hide_window_button();
    if (open_method(game, "TitleMenu", "gameWindowSizeChanged", 2)) hide_window_button();

    if (!open_method(game, "TitleMenu", "setUpIcons", 0)) return;
    /* num * 4 * pixelZoom, and three gaps of 8 */
    unsigned char *width = FIND(code, 0x0a, 0x06, 0x1a, 0x5a, 0x7e), *gaps = FIND(code, 0x07, 0x1f, 24, 0x7e);
    /* rightNeighborID = 81117 of the co-op button */
    unsigned char *neighbour = FIND(code, 0x25, 0x20, 0xdd, 0x3c, 0x01, 0x00, 0x7d);
    unsigned char *window = FIND(code, 0x20, 0xd8, 0x3c, 0x01, 0x00, 0x7d);
    /* buttons.Add(new ClickableTextureComponent("Exit", ...)), the fourth of its kind, whose last
     * step is upNeighborID = 81111 */
    unsigned char *exit = code - 1, *after = NULL;
    for (int i = 0; exit && i < 4; i++) exit = FIND(exit + 1, 0x02, 0x7b, TOKEN, 0x72, TOKEN, 0x08, 0x02, 0x7b);
    if (exit) after = FIND(exit, 0x20, 0xd7, 0x3c, 0x01, 0x00, 0x7d, TOKEN, 0x6f, TOKEN);
    if (!width || !gaps || !neighbour || !exit || !after) {
        missing("the Exit button");
        return;
    }
    width[2] = 0x19; /* 3 */
    gaps[2] = 16;
    neighbour[2] = 0xde; /* 81118, the language button */
    if (window) memset(window + 1, 0xff, 4);
    int32_t distance = (int32_t)(after + 15 - (exit + 5));
    exit[0] = 0x38; /* br */
    memcpy(exit + 1, &distance, 4);
}

static void pause_menu(MonoImage *game) {
    if (!open_method(game, "ExitPage", ".ctor", 4)) return;
    /* if (!Game1.game1.IsMainInstance) exitToDesktop.visible = false; */
    unsigned char *at = FIND(code, 0x6f, TOKEN, 0x2d, 0x0c, 0x02, 0x7b, TOKEN, 0x16, 0x7d);
    if (!at) {
        missing("Exit to Desktop");
        return;
    }
    at[5] = 0x26; /* pop */
    at[6] = 0x00;
}

static void options(MonoImage *game) {
    if (!open_method(game, "OptionsPage", ".ctor", 4)) return;
    /* if (!Game1.conventionMode && Game1.game1.IsMainInstance) { window mode, resolution } */
    unsigned char *window = FIND(code, 0x7e, TOKEN, 0x2d, 0x51, 0x7e, TOKEN, 0x6f, TOKEN, 0x2c, 0x45, 0x02);
    /* if (Game1.game1.IsMainInstance) { vertical sync }, after the one before */
    unsigned char *sync = window ? FIND(window + 0x58, 0x7e, TOKEN, 0x6f, TOKEN, 0x2c, 0x23, 0x02) : NULL;
    if (!window || !sync) {
        missing("the display settings");
        return;
    }
    memset(window, 0, 5);
    window[5] = 0x2b; /* br.s */
    memset(sync, 0, 10);
    sync[10] = 0x2b;
}

static void text_field(MonoImage *game) {
    if (!open_method(game, "TextBox", "Update", 0)) return;
    /* if (Game1.options.gamepadControls && !Game1.lastCursorMotionWasMouse) */
    unsigned char *at = FIND(code, 0x28, TOKEN, 0x7b, TOKEN, 0x2c, 0x0d, 0x7e, TOKEN, 0x2d, 0x06, 0x02);
    if (at) memset(at, 0, 19);
    else missing("the keyboard for controllers only");
}

/* "Press Start to join" also takes the first player, whose farmer then has no controller left. */
static void join_menu(MonoImage *game) {
    if (!open_method(game, "LocalCoopJoinMenu", "update", 1)) return;
    /* for (PlayerIndex playerIndex = PlayerIndex.One; ...) */
    unsigned char *at = FIND(code, 0x3c, TOKEN, 0x16, 0x0b);
    if (at) at[5] = 0x17; /* Two */
    else missing("the first player's way out of the split screen");
}

void menus_change(MonoImage *game) {
    title(game);
    pause_menu(game);
    options(game);
    text_field(game);
    join_menu(game);
}
