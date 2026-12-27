/* Playing together through EmuGo! (see common's port.h). The game's own way to play in the same
 * network does the rest; this only spares the players its address and server settings:
 * - The host's farm opens to other players as soon as someone has joined in EmuGo!.
 * - The guest's title screen goes to the list of the host's cabins, and the Co-op button does. */
#define _GNU_SOURCE /* memmem */
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include <mono/jit/jit.h>
#include <mono/metadata/appdomain.h>
#include <mono/metadata/assembly.h>
#include <mono/metadata/class.h>
#include <mono/metadata/object.h>

#include "dotnet.h"
#include "port.h"
#include "stardew.h"

#define SINGLE_PLAYER 0
#define SERVER 2

static MonoClass *game, *title_menu, *coop_menu, *farmhand_menu, *lan_client;
static MonoVTable *game_statics;
static MonoMethod *get_menu, *get_sub_menu, *set_sub_menu, *new_farmhand_menu, *new_client, *init_client;
static MonoClassField *mode, *multiplayer, *in_position, *retry_time, *retries;
static bool usable;
static int joined; /* the player this session's game has been told about */

static MonoClassField *field(MonoClass *class, const char *name) {
    MonoClassField *found = class ? mono_class_get_field_from_name(class, name) : NULL;
    if (!found) usable = false;
    return found;
}

static MonoMethod *method(MonoClass *class, const char *name, int parameters) {
    MonoMethod *found = class ? mono_class_get_method_from_name(class, name, parameters) : NULL;
    if (!found) usable = false;
    return found;
}

/* A guest gives up after 45 seconds, but the host may still be creating the farm. */
static void wait_longer(MonoImage *image) {
    static const unsigned char limit[] = {0x20, 0xc8, 0xaf, 0x00, 0x00}; /* ldc.i4 45000 */
    const int32_t ms = 30 * 60 * 1000;
    size_t size = 0;
    unsigned char *code = port_method_code(image, "StardewValley.Network", "Client", "connect", 0, &size);
    unsigned char *at = code ? memmem(code, size, limit, sizeof(limit)) : NULL;
    if (at) memcpy(at + 1, &ms, 4);
    else fprintf(stderr, "Unknown version: guests wait for 45 seconds\n");
}

/* The network code looks at this device's network interfaces, only to get a more random number and
 * the address for everyone in the network. Android may refuse that, which would end the game: it
 * goes without, and uses the general address, as it does itself where it finds none. */
static void skip_interfaces(void) {
    MonoAssembly *assembly = port_dotnet_open("Lidgren.Network.dll");
    if (!assembly) return;
    MonoImage *image = mono_assembly_get_image(assembly);
    port_replace_method(image, "Lidgren.Network", "NetUtility", "GetNetworkInterface", 0,
                        (const unsigned char[]){0x14 /* ldnull */, 0x2a /* ret */}, 2);
    size_t size = 0;
    unsigned char *code = port_method_code(image, "Lidgren.Network", "NetUtility", "GetBroadcastAddress", 0, &size);
    /* Its end: ldsfld IPAddress.Broadcast (a field of another library), ret, ldloc.s, ret. */
    unsigned char *end = code && size > 18 ? code + size - 9 : NULL;
    if (end && end[0] == 0x7e && end[4] == 0x0a && end[5] == 0x2a) memcpy(code, end, 6);
    else fprintf(stderr, "Unknown version: no general address\n");
}

void together_start(MonoImage *image) {
    wait_longer(image);
    skip_interfaces();
    usable = true;
    game = mono_class_from_name(image, "StardewValley", "Game1");
    title_menu = mono_class_from_name(image, "StardewValley.Menus", "TitleMenu");
    coop_menu = mono_class_from_name(image, "StardewValley.Menus", "CoopMenu");
    farmhand_menu = mono_class_from_name(image, "StardewValley.Menus", "FarmhandMenu");
    lan_client = mono_class_from_name(image, "StardewValley.Network", "LidgrenClient");
    get_menu = method(game, "get_activeClickableMenu", 0);
    get_sub_menu = method(title_menu, "get_subMenu", 0);
    set_sub_menu = method(title_menu, "set_subMenu", 1);
    new_farmhand_menu = method(farmhand_menu, ".ctor", 1);
    new_client = method(lan_client, ".ctor", 1);
    init_client = method(mono_class_from_name(image, "StardewValley", "Multiplayer"), "InitClient", 1);
    mode = field(game, "multiplayerMode");
    multiplayer = field(game, "multiplayer");
    in_position = field(title_menu, "titleInPosition");
    retry_time = field(lan_client, "retryMs");
    retries = field(lan_client, "maxRetryAttempts");
    if (!usable) fprintf(stderr, "Unknown version: join over the menu, at 127.0.0.1\n");
}

/* The result, or NULL after an exception. */
static MonoObject *call(MonoMethod *method, void *object, void **arguments, bool *ok) {
    MonoObject *error = NULL, *result = mono_runtime_invoke(method, object, arguments, &error);
    if (error) {
        fprintf(stderr, "Playing together: %s\n", mono_class_get_name(mono_object_get_class(error)));
        if (ok) *ok = false;
        return NULL;
    }
    return result;
}

static bool open_farm(void) {
    uint8_t value;
    if (!game_in_world()) return false;
    mono_field_static_get_value(game_statics, mode, &value);
    if (value == SINGLE_PLAYER) {
        value = SERVER; /* the game starts its server by itself now */
        mono_field_static_set_value(game_statics, mode, &value);
    }
    return true;
}

static bool show_cabins(bool first) {
    MonoObject *menu = call(get_menu, NULL, NULL, NULL);
    if (!menu || mono_object_get_class(menu) != title_menu) return false;
    uint8_t ready;
    mono_field_get_value(menu, in_position, &ready);
    MonoObject *sub = call(get_sub_menu, NULL, NULL, NULL);
    if (!ready || (sub ? mono_object_get_class(sub) != coop_menu : !first)) return false;

    /* setMenu(new FarmhandMenu(Game1.multiplayer.InitClient(new LidgrenClient("127.0.0.1")))) */
    MonoDomain *domain = mono_domain_get();
    bool ok = true;
    MonoObject *client = mono_object_new(domain, lan_client);
    call(new_client, client, (void *[]){mono_string_new(domain, "127.0.0.1")}, &ok);
    if (!ok) return true;
    /* It would only ask once, and the host may still be loading the farm. */
    int ms = 3000, often = 1000;
    mono_field_set_value(client, retry_time, &ms);
    mono_field_set_value(client, retries, &often);
    MonoObject *state = NULL;
    mono_field_static_get_value(game_statics, multiplayer, &state);
    if (state) {
        client = call(init_client, state, (void *[]){client}, &ok);
        if (!ok) return true;
    }
    MonoObject *cabins = mono_object_new(domain, farmhand_menu);
    call(new_farmhand_menu, cabins, (void *[]){client}, &ok);
    if (ok) call(set_sub_menu, NULL, (void *[]){cabins}, NULL);
    return true;
}

void together_frame(void) {
    int player = port_player();
    if (player == PORT_ALONE) joined = PORT_ALONE;
    if (player == PORT_ALONE || !usable) return;
    if (!game_statics && !(game_statics = mono_class_vtable(mono_domain_get(), game))) return;
    if (player == PORT_HOST) {
        open_farm(); /* also the next one, after the title screen */
    } else if (show_cabins(joined != player)) {
        joined = player;
    }
}
