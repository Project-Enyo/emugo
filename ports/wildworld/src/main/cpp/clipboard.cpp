/* A keyboard of the game keeps what was copied on it in a buffer of its own, which is lost when it closes. Only the
 * European game's keyboards are known: in the others, copying works as it always did. */
#include "clipboard.h"

#include <string.h>

using namespace melonDS;

namespace {
constexpr u32 RAM = 0x02000000, SIZE = 0x400000, GAME = 0x3FFE0C; /* the game's code, from the card */
constexpr u32 PARTS = 0x295000, PARTS_END = 0x2A0000; /* code that is loaded when it is needed */
constexpr int LONGEST = 192;

struct Keyboard {
    u32 table; /* of its functions: the first word of the object */
    u32 text; /* the buffer within the object */
    int length;
    u32 flags; /* one of them says that there is something to paste */
    u32 full;
    bool lines; /* the text may have more than one */
};
constexpr Keyboard KEYBOARDS[] = {
    {0x0229C628, 0x3E38, 0x20, 0xA4, 0x8, false}, /* chat */
    {0x0229D6F0, 0x183, 0xC0, 0xAC, 0x200, true}, /* letters */
    {0x0229DD98, 0x4084, 0x80, 0xA8, 0x400, true}, /* the notice board */
    {0x0229D6C8, 0x40A8, 0x20, 0xA4, 0x8, false}, /* names */
};

/* The game's letters have numbers of their own, from 1 on. This is what they are. */
char letters[256];
int count;

const Keyboard *keyboard;
u32 object;
std::string known; /* what is in the buffer, in the game's numbers */
std::string device_text; /* in Windows-1252 */

u32 word(const u8 *ram, u32 at) {
    u32 out;
    memcpy(&out, ram + at, 4);
    return out;
}

bool find_letters(const u8 *ram) {
    if (count) return true;
    constexpr char START[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789\x83\x8A";
    for (u32 at = 0xC0000; at < 0x100000; at++) {
        if (memcmp(ram + at, START, sizeof(START) - 1) != 0) continue;
        while (count < 255 && ram[at + count]) count++;
        memcpy(letters + 1, ram + at, count);
        return true;
    }
    return false;
}

/* The code of several keyboards is loaded to the same place, and what they are made of is somewhere behind it. */
bool find_keyboard(const u8 *ram) {
    if (keyboard && word(ram, object) == keyboard->table) return true;
    keyboard = nullptr;
    static int pictures;
    if (pictures++ % 8) return false;
    for (const Keyboard &one : KEYBOARDS) {
        /* The first function in its table is one of its own. */
        const u32 first = word(ram, one.table - RAM);
        if (!(first & 1) || first < RAM + PARTS || first >= RAM + PARTS_END) continue;
        for (u32 at = PARTS_END; at + one.text + one.length < SIZE; at += 4) {
            if (word(ram, at) != one.table) continue;
            keyboard = &one;
            object = at;
            return true;
        }
    }
    return false;
}

std::string to_game(const std::string &text) {
    std::string out;
    for (char c : text) {
        if (c == '\r') continue;
        if (c == '\t' || (c == '\n' && !keyboard->lines)) c = ' ';
        const void *at = c ? memchr(letters + 1, c, count) : nullptr;
        if (at && int(out.size()) < keyboard->length - 1) out.push_back(char(static_cast<const char *>(at) - letters));
    }
    return out;
}
}

void clipboard::update(NDS &nds, const Device &device) {
    u8 *ram = nds.MainRAM;
    const bool was_open = keyboard;
    const u32 before = object;
    if (memcmp(ram + GAME, "ADMP", 4) != 0 || !find_keyboard(ram) || !find_letters(ram)) return;
    char *buffer = reinterpret_cast<char *>(ram) + object + keyboard->text;
    const bool fresh = !was_open || object != before;
    if (fresh) known.clear();
    std::string now(buffer, strnlen(buffer, keyboard->length));
    if (!fresh && !now.empty() && now != known) {
        known = now;
        device_text.clear();
        for (char c : now) device_text.push_back(u8(c) <= count ? letters[u8(c)] : ' ');
        device.put(device_text);
        return;
    }
    if (!device.fetch(device_text) && !fresh) return;
    const std::string text = to_game(device_text);
    if (text.empty()) return;
    memset(buffer, 0, keyboard->length);
    memcpy(buffer, text.data(), text.size());
    known = text;
    u16 flags;
    memcpy(&flags, ram + object + keyboard->flags, 2);
    flags |= keyboard->full;
    memcpy(ram + object + keyboard->flags, &flags, 2);
}
