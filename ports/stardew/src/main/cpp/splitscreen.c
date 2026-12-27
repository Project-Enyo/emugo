/* The game's own split screen, for up to four people. Whoever presses Start on another controller
 * is asked to join. Until then a controller belongs to the first player, so that one person can put
 * the device away and go on with a controller. */
#include <stdint.h>
#include <stdlib.h>

#include <mono/jit/jit.h>
#include <mono/metadata/appdomain.h>
#include <mono/metadata/class.h>
#include <mono/metadata/object.h>

#include "SDL_gamecontroller.h"
#include "port.h"
#include "stardew.h"

#define START (1u << SDL_CONTROLLER_BUTTON_START)

static MonoClass *runner, *game, *join_menu;
static MonoMethod *get_menu;
static MonoClassField *runner_instance, *instances, *controller;

void splitscreen_start(MonoImage *image) {
    runner = mono_class_from_name(image, "StardewValley", "GameRunner");
    game = mono_class_from_name(image, "StardewValley", "Game1");
    join_menu = mono_class_from_name(image, "StardewValley.Menus", "LocalCoopJoinMenu");
    if (!runner || !game) return;
    runner_instance = mono_class_get_field_from_name(runner, "instance");
    instances = mono_class_get_field_from_name(runner, "gameInstances");
    controller = mono_class_get_field_from_name(game, "instancePlayerOneIndex");
    get_menu = mono_class_get_method_from_name(game, "get_activeClickableMenu", 0);
}

/* The players on this screen; joined: which controllers they have. */
static int players(bool joined[PADS]) {
    MonoVTable *statics = runner ? mono_class_vtable(mono_domain_get(), runner) : NULL;
    MonoObject *object = NULL, *list = NULL;
    if (!statics || !runner_instance || !instances || !controller) return 1;
    mono_field_static_get_value(statics, runner_instance, &object);
    if (object) mono_field_get_value(object, instances, &list);
    if (!list) return 1;
    MonoClass *type = mono_object_get_class(list);
    MonoClassField *items = mono_class_get_field_from_name(type, "_items");
    MonoClassField *size = mono_class_get_field_from_name(type, "_size");
    if (!items || !size) return 1;
    MonoArray *array = NULL;
    int count = 0;
    mono_field_get_value(list, items, &array);
    mono_field_get_value(list, size, &count);
    for (int i = 0; array && joined && i < count; i++) {
        MonoObject *one = mono_array_get(array, MonoObject *, i);
        int index = -1;
        if (one) mono_field_get_value(one, controller, &index);
        if (index >= 0 && index < PADS) joined[index] = true;
    }
    return count;
}

int splitscreen_players(void) { return players(NULL); }

/* Whether Start on another controller lets someone join, or would only be lost. */
static bool can_join(int count) {
    if (count > 1 || game_in_world()) return true;
    MonoObject *error = NULL, *menu = get_menu ? mono_runtime_invoke(get_menu, NULL, NULL, &error) : NULL;
    return !error && menu && mono_object_get_class(menu) == join_menu;
}

void port_pads(uint32_t buttons[PADS], int16_t axes[PADS][PAD_AXES]) {
    bool others = false, joined[PADS] = {true};
    for (int i = 1; i < PADS; i++) {
        others |= buttons[i] != 0;
        for (int a = 0; a < PAD_AXES; a++) others |= axes[i][a] != (a < 4 ? 0 : INT16_MIN);
    }
    if (!others) return;
    int count = players(joined);
    uint32_t own = can_join(count) ? START : 0;
    for (int i = 1; i < PADS; i++) {
        if (joined[i]) continue;
        buttons[0] |= buttons[i] & ~own;
        buttons[i] &= own;
        for (int a = 0; a < PAD_AXES; a++) {
            bool more = a < 4 ? abs(axes[i][a]) > abs(axes[0][a]) : axes[i][a] > axes[0][a];
            if (more) axes[0][a] = axes[i][a];
            axes[i][a] = a < 4 ? 0 : INT16_MIN;
        }
    }
}
