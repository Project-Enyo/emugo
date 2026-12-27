/* Runs the player's own copy of Stardew Valley on .NET; see common's dotnet.c. */
#include <stddef.h>
#include <string.h>

#include <mono/metadata/assembly.h>

#include "dotnet.h"
#include "port.h"
#include "stardew.h"

int port_main(void) {
    MonoDomain *domain = port_dotnet_start("stardew");
    if (!domain) return -1;
    MonoAssembly *assembly = port_dotnet_open("Stardew Valley.dll");
    if (!assembly) return -1;
    MonoImage *game = mono_assembly_get_image(assembly);
    menus_change(game);
    touch_start(game);
    together_start(game);
    splitscreen_start(game);
    return port_dotnet_run(domain, assembly);
}
