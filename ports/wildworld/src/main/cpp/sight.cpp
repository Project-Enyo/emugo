/* The code is found by how it looks, as it is elsewhere in each language's version of the game. */
#include "sight.h"

#include <string.h>

#include <initializer_list>
#include <iterator>

using namespace melonDS;

namespace {
constexpr u32 RAM = 0x02000000, CODE = 0x300000; /* the game's code is in the first 3 MB */
constexpr int ANY = -1;

struct Place {
    std::initializer_list<int> looks; /* 16 bits each */
    u32 at = 0; /* 0: not found yet */
    /* Is it there now? What else is loaded to the same place must not be touched. */
    bool there(const u8 *ram, u32 where) const {
        for (int look : looks) {
            u16 code;
            memcpy(&code, ram + where, 2);
            if (look != ANY && code != look) return false;
            where += 2;
        }
        return true;
    }
    bool find(const u8 *ram, bool search) {
        if (at) return there(ram, at);
        if (!search) return false;
        const u16 *code = reinterpret_cast<const u16 *>(ram), first = u16(*looks.begin());
        for (u32 where = 0; where < CODE; where += 2)
            if (code[where / 2] == first && there(ram, where)) {
                at = where;
                return true;
            }
        return false;
    }
};

/* The planes at the sides of what the camera sees, for people and animals: near * tan(angle) * aspect ratio. */
Place planes{{0x6CE8 /* ldr r0, [r5, #0x4c] */, 0x1C21 /* adds r1, r4, #0 */, ANY, ANY, 0x4243, 0x9300, 0x4261, 0x9101}};
/* Trees, buildings and what lies on the ground: 9 tiles to the right of the middle, */
Place first_tile{{0x6B81 /* ldr r1, [r0, #0x38] */, ANY /* ldr r0, =9 tiles */, 0x1809, 0x1C38, 0x3094, 0x62C1}};
/* the same as a number, */
Place first_column{{0x6C00, 0x1A08, 0x60F8, 0x2009 /* movs r0, #9 */, 0x6138}};
/* and to the left. */
Place last_column{{0x6138, 0x2008 /* movs r0, #8 */, 0x43C1 /* mvns r1, r0 */, 0x6938, 0x4288}};
constexpr u32 TILE = 0x2000, COLUMNS = 13;

/* Where a face is in the picture with all 32, by its number in r0, from 1 on: 16 in a row. In the European game it is
 * here, others have to be searched. */
Place face{{0x1E42 /* subs r2, r0, #1 */, 0x1C11, 0x200F, 0x4001, 0x0189, 0x1110, 0x02C0, 0x180E /* adds r6, r1, r0 */}, 0x297822};
constexpr u16 MENDED[] = {
    0x2A1F, /* cmp r2, #31 */
    0xDD00, /* ble, over the next one */
    0x221F, /* movs r2, #31: an empty one */
    0x0191, /* lsls r1, r2, #6 */
    0x0910, /* lsrs r0, r2, #4 */
    0x0280, /* lsls r0, r0, #10 */
};
/* Only there in the taxi: past its right pillar there is nothing. */
Place taxi{{0x6834, 0x6876, 0x6214, 0x6256, 0x4308, 0x6018, 0x2400, 0x1C2E, 0x361E, 0xE01F}, 0x25C664};
constexpr int CLOSER = 72; /* 1/64 */
constexpr u32 GAME = 0x3FFE0C; /* its code, from the card */
}

void sight::widen(NDS &nds) {
    static int pictures;
    bool search = pictures++ % 60 == 0;
    const u8 *ram = nds.MainRAM;
    nds.GPU.GPU3D.Zoom = taxi.find(ram, search) ? CLOSER : 64;
    if (planes.find(ram, search)) {
        nds.ARM9Write16(RAM + planes.at, 0x2072); /* movs r0, #0x72 */
        nds.ARM9Write16(RAM + planes.at + 2, 0x01A1); /* lsls r1, r4, #6: together 16:9 */
    }
    if (first_tile.find(ram, search)) {
        u16 load;
        memcpy(&load, ram + first_tile.at + 2, 2);
        u32 number = ((first_tile.at + 2 + 4) & ~3u) + (load & 0xFF) * 4, value;
        memcpy(&value, ram + number, 4);
        if (load >> 8 == 0x48 && value == 9 * TILE) nds.ARM9Write32(RAM + number, COLUMNS * TILE);
        if (first_column.find(ram, search)) nds.ARM9Write16(RAM + first_column.at + 6, 0x2000 | COLUMNS);
        if (last_column.find(ram, search)) nds.ARM9Write16(RAM + last_column.at + 2, 0x2000 | (COLUMNS - 1));
    }
}

void sight::mend(NDS &nds) {
    static int pictures;
    const u8 *ram = nds.MainRAM;
    if (!face.find(ram, false)) {
        if (pictures++ % 60 || !memcmp(ram + GAME, "ADMP", 4)) return;
        const u32 before = face.at;
        face.at = 0;
        if (!face.find(ram, true)) {
            face.at = before;
            return;
        }
    }
    for (u32 i = 0; i < std::size(MENDED); i++) nds.ARM9Write16(RAM + face.at + 2 + i * 2, MENDED[i]);
}
