/* The buttons to copy and paste on the game's keyboards use Android's clipboard. */
#pragma once

#include <string>

#include "NDS.h"

namespace clipboard {
/* The device's clipboard, in Windows-1252. */
struct Device {
    /* Its text, if there is a new one since the last call. */
    bool (*fetch)(std::string &text);
    void (*put)(const std::string &text);
};
/* To be called after each picture. */
void update(melonDS::NDS &nds, const Device &device);
}
