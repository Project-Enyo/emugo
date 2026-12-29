/* Leaves out Ghostship's own menu. main.c keeps the Select button from opening it; this closes what
 * an earlier version may have left open, as nothing else could any more. The other settings made
 * there stay. See cmake/no_menu.cmake. */
#include <libultraship/bridge/consolevariablebridge.h>

#include "port/ui/cvar_prefixes.h"

/* GhostshipGui::SetupMenu(), which runs before any window reads whether it is open. */
extern "C" void __real__ZN12GhostshipGui9SetupMenuEv();

extern "C" void __wrap__ZN12GhostshipGui9SetupMenuEv() {
    for (const char* window :
         { CVAR_WINDOW("Menu"), CVAR_WINDOW("DevConsole"), CVAR_WINDOW("EventDebugger"), CVAR_WINDOW("GfxDebugger"),
           CVAR_WINDOW("ObjectViewer"), CVAR_WINDOW("SaveEditor"), CVAR_WINDOW("ControllerConfiguration"),
           CVAR_WINDOW("InputViewer"), CVAR_WINDOW("InputViewerSettings"), CVAR_WINDOW("ShaderSettings"),
           CVAR_WINDOW("CheckTracker"), CVAR_WINDOW("CheckTrackerSettings"), CVAR_WINDOW("EntranceTracker"),
           CVAR_WINDOW("EntranceTrackerSettings"), CVAR_WINDOW("ModBuildLog") }) {
        CVarClear(window);
    }
    /* Ghostship's touch controls have a button for the menu. */
    CVarSetInteger("gTouchControls.Enabled", 0);
    __real__ZN12GhostshipGui9SetupMenuEv();
}
