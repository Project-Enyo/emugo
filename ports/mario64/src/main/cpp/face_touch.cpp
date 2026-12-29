/* A finger on Mario's face in the title and game over screens: it is the hand there, which the
 * player otherwise moves with the stick, and holds A. The linker sends the game's two calls into
 * the face's code through here, so Ghostship itself stays unchanged. See cmake/face_touch.cmake. */
#include <SDL2/SDL.h>
#include <imgui.h>
#include <libultraship/libultraship.h>

#include <algorithm>
#include <cmath>

#include "port/Engine.h"

extern "C" {
#include "goddard/gd_main.h"

extern u16 sDemoCountdown;
void __real_gd_copy_p1_contpad(OSContPad* pad);
void __real_gd_vblank(void);
}
#undef printf

namespace {
bool touching;
SDL_FingerID finger;
/* The finger in the face's coordinates, now and when it took hold. */
int x, y, startX, startY;

/* The finger that holds the face, or the first new one. */
const SDL_Finger* FindFinger() {
    for (int d = 0; d < SDL_GetNumTouchDevices(); d++) {
        const SDL_TouchID device = SDL_GetTouchDevice(d);
        for (int i = 0; i < SDL_GetNumTouchFingers(device); i++) {
            const SDL_Finger* found = SDL_GetTouchFinger(device, i);
            if (found != nullptr && (!touching || found->id == finger)) {
                return found;
            }
        }
    }
    return nullptr;
}

bool Locate(const SDL_Finger* found) {
    const auto interpreter = GameEngine_GetInterpreter();
    const auto& view = interpreter->mGameWindowViewport;
    const float aspect = interpreter->mCurDimensions.aspect_ratio;
    if (view.width <= 0 || view.height <= 0 || aspect <= 0) {
        return false;
    }
    /* The picture fills the view or has bars; the face is always in the middle, 240 lines high. */
    const float height = std::min((float)view.height, view.width / aspect);
    const ImVec2 display = ImGui::GetIO().DisplaySize;
    const float dx = (found->x * display.x - (view.x + view.width / 2.0f)) * 240.0f / height;
    const float dy = (found->y * display.y - (view.y + view.height / 2.0f)) * 240.0f / height;
    /* Where the game looks for the parts of the face, they are this much closer to the middle than
     * in its picture: world_pos_to_screen_coords() has 256 for what is 120 / tan(45° / 2). */
    const float scale = 256.0f * 0.41421356f / 120.0f;
    x = (int)std::lround(160.0f + dx * scale);
    y = (int)std::lround(120.0f + dy * scale);
    return true;
}
} // namespace

/* Before the face is drawn: the buttons it sees. */
extern "C" void __wrap_gd_copy_p1_contpad(OSContPad* pad) {
    const SDL_Finger* found = FindFinger();
    /* Not while the player already pulls with the A button. */
    if (found == nullptr || (!touching && (pad->button & A_BUTTON)) || !Locate(found)) {
        touching = false;
        __real_gd_copy_p1_contpad(pad);
        return;
    }
    touching = true;
    finger = found->id;
    OSContPad held = *pad; /* the game itself does not get to see this A */
    held.button |= A_BUTTON;
    held.stick_x = held.stick_y = 0;
    __real_gd_copy_p1_contpad(&held);
    sDemoCountdown = 0;
}

/* After that: the hand moves. */
extern "C" void __wrap_gd_vblank(void) {
    if (touching) {
        if (!gGdCtrl.dragging) {
            startX = x;
            startY = y;
            gGdCtrl.csrX = x;
            gGdCtrl.csrY = y;
        } else {
            /* The game puts the hand on the part it took hold of, and lets it slip back from there. */
            gGdCtrl.csrX = gGdCtrl.dragStartX + x - startX;
            gGdCtrl.csrY = gGdCtrl.dragStartY + y - startY;
        }
    }
    __real_gd_vblank();
}
