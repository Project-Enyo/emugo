/* The code is found by how it looks, as it is elsewhere in each language's version of the game. */
#include "sight.h"

#include <string.h>

#include <initializer_list>
#include <iterator>
#include <utility>

#include "shapes.h"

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
/* Where an angle is looked up in the table of sines: its last 4 bits are cut off first. */
struct Lookup {
    std::initializer_list<int> looks;
    u32 cut; /* from its start to the instruction that does so, */
    bool arm;
    u32 load; /* and to the one that loads the table's address */
    u32 at[4] = {}; /* some are there for each axis */
    int count = 0;
};
Lookup lookups[] = {
    /* how something is turned: a matrix, */
    {{0x1801, 0xE1A0, 0x1821, 0xE1A0, ANY, 0xE1A0, 0x2081, 0xE1A0, 0x1001, 0xE282, ANY, 0xE59F, 0xC082, 0xE1A0, 0x2081, 0xE1A0}, 8, true, 20},
    /* a vector */
    {{0x1801, 0xE1A0, 0x1821, 0xE1A0, ANY, 0xE1A0, 0x2081, 0xE1A0, 0x1001, 0xE282, ANY, 0xE59F, 0x4082, 0xE1A0, 0x2081, 0xE1A0}, 8, true, 20},
};
/* Where a thing in the world is, and the camera: around the axis of the roll, by an angle from a division that is rounded
 * and with rounded sines. NDS::ARM9Write32 does that instead, exactly. */
const Place roll{{0x68A0 /* ldr r0, [r4, #8] */, ANY, 0x6809, ANY, ANY, ANY /* ldr r1, =0x2999 */, 0x4348, 0x0100, ANY, 0x6820, 0x6028, ANY, 0x0C00}};
/* And back, which only knew 4096 places around it: whom the camera follows went in steps of those. */
const Place flat{{0x68A0 /* ldr r0, [r4, #8] */, 0x6861 /* ldr r1, [r4, #4] */, ANY, ANY, 0x1C06, 0x6820, 0x6028, 0x68A0, 0x1C01}};
constexpr u32 FLAT_END = 52, FLAT_FAR = 38, FLAT_AROUND = 46, AROUND = 0xC4EC6;
constexpr u32 ROLL_END = 60, ROLL_TURN = 10, ROLL_ANGLE = 16, ROLL_FAR = 30, ROLL_TABLE = 36;
/* What puts one's pattern behind the menu, what makes a sound, and where the game's loop has something to do. */
const Place pattern{{0xB5F0, 0xB085, 0x9001, 0x4939, 0x7809, 0x2904, 0xD002}, 0x06E3AC};
const Place sound{{0x1C01, 0x4801, 0x4B01, 0x4718}, 0x004100};
const Place loop{{0x2000, 0x8038, ANY /* bl */, ANY, 0x1C20}, 0x06D9A2};
/* That is called instead first. It makes the sound that is wanted. If the dots are wanted and there is another pattern, it
 * takes the one with the dots, has it drawn and makes a sound too. */
constexpr u16 OURS[] = {
    0xB51F, /* push {r0-r4, lr} */
    0x4C10, /* ldr r4, =wanted */
    0x6860, /* ldr r0, [r4, #4] */
    0x2800, 0xD003, /* cmp r0, #0; beq over the next four */
    0x2100, 0x6061, /* wanted[1] = 0 */
    0x4B12, 0x4798, /* sound */
    0x6820, /* ldr r0, [r4] */
    0x2800, 0xD010, /* cmp r0, #0; beq out */
    0x2000, 0x6020, /* wanted[0] = 0 */
    0x4B0A, 0x4798, /* who plays */
    0x4B0A, 0x4798, /* where their pattern is */
    0x8801, /* ldrh r1, [r0] */
    0x4A0A, /* ldr r2, =the one with the dots */
    0x4291, 0xD006, /* cmp r1, r2; beq out */
    0x8002, /* strh r2, [r0] */
    0x2005, 0x4B08, 0x4798, /* draws it on the lower screen */
    0x206B, 0x4B08, 0x4798, /* sound 0x6B */
    0xBC1F, /* out: pop {r0-r4} */
    0, 0, /* bl, to what it is called instead of */
    0xBD00, /* pop {pc} */
    0,
};
constexpr int INSTEAD = 30, NUMBERS = 6;
constexpr u32 PRESS = 1; /* the sound of the game's buttons */
constexpr u32 HERE = 0x01FFFE00; /* the game does not use the end of this memory */
static_assert(sizeof(OURS) + (NUMBERS + 2) * 4 <= 0x100); /* see LOOKS */
/* What makes the camera's matrix, from where it is, what is up and what it looks at. Only the matrix is kept, and rounded.
 * That is called first, which keeps the other two for GPU3D::WatchView. */
const Place look_at{{0xD024, 0xE24D, 0x9000, 0xE1A0, 0x6000, 0xE599, 0x5000, 0xE592, 0x0000, 0xE28D, 0x5005, 0xE046, 0x5000, 0xE58D, 0x7004, 0xE599}, 0x114654 /* its second instruction */};
constexpr u32 LOOKS = 0x01FFFF00, LOOK_AT = 0xE92D43F0 /* push {r4-r9, lr}, its first one */;
constexpr u32 KEEP[] = {
    0xE92D40F8, /* push {r3-r7, lr} */
    0xE59F3030, /* ldr r3, =kept */
    0xE5934000, 0xE2844001, 0xE4834004, /* counts */
    0xE2044003, 0xE0844084, 0xE0833184, /* r3 += (r4 & 3) * 24 */
    0xE8900070, 0xE8A30070, /* where it is, in r0 */
    0xE8920070, 0xE8830070, /* what it looks at, in r2 */
    0xE8BD40F8, /* pop {r3-r7, lr} */
    LOOK_AT,
    0, /* b, to the second one */
    LOOKS + 64,
};
static_assert(sizeof(KEEP) == 64);
constexpr u32 FINE = 0x0C000000; /* our table, see NDS::ARM9Read16 */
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

void sight::smooth(NDS &nds) {
    static int pictures;
    const u8 *ram = nds.MainRAM;
    const bool search = pictures % 60 == 0 && pictures < 60 * 20;
    pictures++;
    auto word = [&](u32 at) {
        u32 value = 0;
        if (at + 4 <= nds.MainRAMMask + 1) memcpy(&value, ram + at, 4);
        return value;
    };
    static u32 rolls[4], back;
    static int num_rolls;
    if (!num_rolls && search)
        for (u32 where = 0; where < CODE && num_rolls < int(std::size(rolls)); where += 2) {
            if (roll.there(ram, where)) rolls[num_rolls++] = where;
            if (flat.there(ram, where)) back = where;
        }
    auto half = [&](u32 where) { return u16(word(where)); };
    /* Where the number is that this loads. */
    auto number = [&](u32 where) { return ((where + 4) & ~3u) + (half(where) & 0xFF) * 4; };
    for (int i = 0; i < num_rolls; i++) {
        const u32 at = rolls[i];
        if (!roll.there(ram, at)) continue;
        const u16 angle = half(at + ROLL_ANGLE), away = half(at + ROLL_FAR);
        if (half(at + ROLL_TURN) >> 8 != 0x49 || word(number(at + ROLL_TURN)) != 0x2999 || half(at + ROLL_TABLE) >> 8 != 0x49 ||
            (angle & 0xFFF8) != 0x1400 /* asrs, r0, #16 */ || (away & 0xFFC7) != 0x1C00 /* adds r0, */ || at % 4 != 2)
            continue;
        const u32 table = number(at + ROLL_TABLE);
        const u16 to = angle & 7, from = away >> 3 & 7;
        const u16 code[] = {
            u16(0x4A00 | (table - ((at + 6 + 4) & ~3u)) / 4), /* ldr r2, =FINE */
            0x2301, 0x049B, 0x18D2, /* r2 += 1 << 18 */
            0x6010, 0x6051, u16(0x6090 | from), /* str r0, [r2]; str r1, [r2, #4]; str, [r2, #8] */
            0x6820, 0x6028, /* one side stays */
            0x6810, 0x6068, 0x6850, 0x60A8, /* the others are there */
            u16(0x6890 | to), /* ldr, [r2, #8]: the angle */
            u16(0xE000 | (ROLL_END - (6 + 14 * 2) - 4) / 2), /* b */
        };
        nds.ARM9Write32(RAM + table, FINE);
        /* The other way is just before the first one, and takes its number too. */
        const u32 far = number(back + FLAT_FAR), call = word(back + FLAT_AROUND);
        const u32 around = ((back + FLAT_AROUND + 4 + (s32(call << 21 | (call >> 16 & 0x7FF) << 10) >> 9)) & ~3u) + 0x58;
        if (back && i == 0 && back % 4 == 0 && table > back && table - back < 1000 && flat.there(ram, back) &&
            half(back + FLAT_FAR) >> 8 == 0x49 && word(around) == AROUND) {
            const u16 other[] = {
                u16(0x4B00 | (table - ((back + 4 + 4) & ~3u)) / 4), /* ldr r3, =FINE */
                0x2701, 0x04BF, 0x19DB, 0x3310, /* r3 += (1 << 18) + 16 */
                0x6018, 0x6059, /* str r0, [r3]; str r1, [r3, #4] */
                u16(0x4A00 | (far - ((back + 18 + 4) & ~3u)) / 4), 0x609A, /* how far the ground is: [r3, #8] */
                0x4A05, 0x60DA, /* how far around: [r3, #12] */
                0x6820, 0x6028, 0x6818, 0x6068, 0x6858, 0x60A8, 0x689E,
                u16(0xE000 | (FLAT_END - (4 + 18 * 2) - 4) / 2), /* b */
                0, /* to a multiple of 4 */
            };
            static_assert(4 + sizeof(other) == 44);
            for (u32 k = 0; k < std::size(other); k++) nds.ARM9Write16(RAM + back + 4 + k * 2, other[k]);
            nds.ARM9Write32(RAM + back + 44, AROUND);
        }
        for (u32 k = 0; k < std::size(code); k++) nds.ARM9Write16(RAM + at + 6 + k * 2, code[k]);
    }
    for (Lookup &one : lookups) {
        const Place place{one.looks};
        if (!one.count && search)
            for (u32 where = 0; where < CODE && one.count < int(std::size(one.at)); where += 2)
                if (place.there(ram, where)) one.at[one.count++] = where;
        for (int i = 0; i < one.count; i++) {
            const u32 at = one.at[i], cut = at + one.cut, load = at + one.load;
            if (!place.there(ram, at)) continue;
            /* Only where it is all as expected: the address of a table that starts with sines and cosines. */
            const u32 was = word(cut), loads = word(load);
            if (one.arm ? was != 0xE1A01241 : u16(was) != 0x1100) continue;
            const u32 from = one.arm ? load + 8 + (loads & 0xFFF) : ((load + 4) & ~3u) + (loads & 0xFF) * 4;
            const u32 table = word(from) - RAM;
            if (table >= CODE || word(table) != 0x10000000 || word(table + 4) != 0x10000006) continue;
            nds.ARM9Write32(RAM + from, FINE);
            if (one.arm) nds.ARM9Write32(RAM + cut, 0xE1A01001); /* mov r1, r1 */
            else nds.ARM9Write16(RAM + cut, 0x0000); /* movs r0, r0 */
        }
    }
}

bool sight::signal(NDS &nds, bool first, int number) {
    const u8 *sprite = &nds.GPU.OAM[(first ? 0 : 0x400) + number * 8];
    const u32 control = first ? nds.GPU.GPU2D_A.DispCnt : nds.GPU.GPU2D_B.DispCnt;
    if (sprite[1] & 0xE1 || sprite[3] >> 6 != 1) return false; /* 16 x 16, 16 colors, not turned */
    const u32 at = u32(sprite[4] | (sprite[5] & 3) << 8) << (control & 1 << 4 ? 5 + (control >> 20 & 3) : 5);
    u32 tile[8];
    for (u32 i = 0; i < 8; i++)
        tile[i] = first ? nds.GPU.ReadVRAM_AOBJ<u32>(0x06400000 + at + i * 4) : nds.GPU.ReadVRAM_BOBJ<u32>(0x06600000 + at + i * 4);
    return shapes::signal(reinterpret_cast<const u8 *>(tile)) >= 0;
}

bool sight::black(NDS &nds, int screen) {
    auto &gpu = nds.GPU;
    const bool first = (screen == 0) == gpu.ScreenSwap;
    const auto &unit = first ? gpu.GPU2D_A : gpu.GPU2D_B;
    const u32 control = unit.DispCnt;
    const u16 brightness = first ? gpu.MasterBrightnessA : gpu.MasterBrightnessB;
    const int mode = control >> 16 & (first ? 3 : 1), kinds = control & 7;
    if (mode == 0 || (control & 1 << 7) || (brightness >> 14 == 2 && (brightness & 31) >= 16)) return true;
    /* What a window shows is not looked at. */
    if (mode > 1 || (control & 0xE000)) return false;
    const int effect = unit.BlendCnt >> 6 & 3;
    const u32 darkened = effect == 3 && unit.EVY >= 16 ? unit.BlendCnt & 0x3F : 0, mixed = effect == 1 ? unit.BlendCnt & 0x3F : 0;
    const u16 *palette = reinterpret_cast<const u16 *>(&gpu.Palette[first ? 0 : 0x400]);
    const u8 *sprites = &gpu.OAM[first ? 0 : 0x400];
    auto read = [&](u32 at) { return first ? gpu.ReadVRAM_ABG<u16>(0x06000000 + at) : gpu.ReadVRAM_BBG<u16>(0x06200000 + at); };
    /* From the front to the back. */
    for (int order = 0; order < 4; order++) {
        for (int i = 0; control & 1 << 12 && !(darkened & 1 << 4) && i < 128; i++)
            if ((sprites[i * 8 + 1] & 3) != 2 && sprites[i * 8] < 192 && (sprites[i * 8 + 5] >> 2 & 3) == order &&
                !signal(nds, first, i))
                return false;
        for (int layer = 0; layer < 4; layer++) {
            const u16 own = unit.BGCnt[layer];
            if (!(control & 1 << (8 + layer)) || (own & 3) != order || darkened & 1 << layer) continue;
            if (first && layer == 0 && control & 1 << 3) {
                if (gpu.GPU3D.RenderNumPolygons) return false;
                continue;
            }
            /* One tile all over it, of one color. */
            const bool text = layer < 2 || kinds == 0 || (layer == 2 && (kinds == 1 || kinds == 3));
            if (!text || own & 1 << 7 || mixed & 1 << layer) return false;
            const u32 map = (own >> 8 & 31) * 0x800 + (first ? (control >> 27 & 7) * 0x10000 : 0);
            const u32 tiles = (own >> 2 & 15) * 0x4000 + (first ? (control >> 24 & 7) * 0x10000 : 0);
            const int left = unit.BGXPos[layer] >> 3, top = unit.BGYPos[layer] >> 3;
            const int columns = own & 1 << 14 ? 64 : 32, rows = own & 1 << 15 ? 64 : 32;
            const u16 tile = read(map + ((top & 31) * 32 + (left & 31)) * 2 +
                                  ((left & (columns - 1)) >> 5) * 0x800 + ((top & (rows - 1)) >> 5) * (columns / 32) * 0x800);
            for (int y = top; y < top + 25; y++)
                for (int x = left; x < left + 33; x++)
                    if (read(map + ((y & 31) * 32 + (x & 31)) * 2 + ((x & (columns - 1)) >> 5) * 0x800 +
                             ((y & (rows - 1)) >> 5) * (columns / 32) * 0x800) != tile)
                        return false;
            const u32 at = tiles + (tile & 0x3FF) * 32;
            const u16 dots = read(at);
            if (dots != (dots & 15) * 0x1111) return false;
            for (int i = 2; i < 32; i += 2)
                if (read(at + i) != dots) return false;
            if (dots) return !(palette[(tile >> 12) * 16 + (dots & 15)] & 0x7FFF);
        }
    }
    return darkened & 0x20 || !(palette[0] & 0x7FFF);
}

bool sight::menu(NDS &nds) {
    const auto &screen = nds.GPU.GPU2D_B;
    /* Not all of its pages use the second layer; then whatever had it before is still to be read there. */
    return screen.DispCnt & 1 << 10 && (!(screen.DispCnt & 1 << 9) || screen.BGCnt[1] == 0x0D02) && screen.BGCnt[2] == 0x0E03 && screen.BGCnt[3] == 0x0F02;
}

/* Has our code called, where something is wanted then: the dots, or a sound. */
static bool ours(NDS &nds, int what, u32 value) {
    const u8 *ram = nds.MainRAM;
    if (!pattern.there(ram, pattern.at) || !sound.there(ram, sound.at) || !loop.there(ram, loop.at)) return false;
    auto half = [&](u32 at) { return u32(ram[at] | ram[at + 1] << 8); };
    /* Where a bl goes, and one that goes there. */
    auto target = [&](u32 at) {
        const s32 way = s32((half(at) & 0x7FF) << 21 | (half(at + 2) & 0x7FF) << 10) >> 9;
        return RAM + at + 4 + way;
    };
    auto call = [](u32 from, u32 to) {
        const u32 way = to - from - 4;
        return 0xF000 | (way >> 12 & 0x7FF) | (0xF800 | (way >> 1 & 0x7FF)) << 16;
    };
    const u32 at = loop.at + 4, wanted = HERE + sizeof(OURS) + NUMBERS * 4;
    u8 *here = &nds.ARM9.ITCM[HERE & 0x7FFF];
    if (target(at) != HERE) {
        const u32 numbers[NUMBERS + 2] = {wanted, target(pattern.at + 0x18) | 1, target(pattern.at + 0x1E) | 1, 0x11FA, (RAM + pattern.at) | 1, (RAM + sound.at) | 1};
        const u32 then = call(HERE + INSTEAD * 2, target(at));
        memcpy(here, OURS, sizeof(OURS));
        memcpy(here + INSTEAD * 2, &then, 4);
        memcpy(here + sizeof(OURS), numbers, sizeof(numbers));
        const u32 first = call(RAM + at, HERE);
        nds.ARM9Write16(RAM + at, u16(first));
        nds.ARM9Write16(RAM + at + 2, u16(first >> 16));
    }
    memcpy(here + (wanted - HERE) + what * 4, &value, 4);
    return true;
}

/* The camera has to be known more exactly than the DS does. */
void sight::keep(NDS &nds) {
    const u8 *ram = nds.MainRAM;
    static Place place = look_at;
    static int pictures;
    if (!place.there(ram, place.at)) {
        if (pictures++ % 60 || pictures > 60 * 20) return;
        const u32 before = place.at;
        place.at = 0;
        if (!place.find(ram, true)) {
            place.at = before;
            return;
        }
    }
    auto jump = [](u32 from, u32 to) { return 0xEA000000 | ((to - from - 8) >> 2 & 0xFFFFFF); };
    const u32 at = RAM + place.at - 4;
    u32 first;
    memcpy(&first, ram + place.at - 4, 4);
    if (first == LOOK_AT) {
        u32 code[std::size(KEEP)];
        memcpy(code, KEEP, sizeof(code));
        code[14] = jump(LOOKS + 14 * 4, at + 4);
        memcpy(&nds.ARM9.ITCM[LOOKS & 0x7FFF], code, sizeof(code));
        memset(&nds.ARM9.ITCM[(LOOKS & 0x7FFF) + 64], 0, 100);
        nds.ARM9Write32(at, jump(at, LOOKS));
    } else if (first != jump(at, LOOKS)) return;
    nds.GPU.GPU3D.Looks = reinterpret_cast<const u32 *>(&nds.ARM9.ITCM[(LOOKS & 0x7FFF) + 64]);
}

void sight::press(NDS &nds) { ours(nds, 1, PRESS); }

void sight::dots(NDS &nds) {
    const u8 *ram = nds.MainRAM;
    if (!pattern.there(ram, pattern.at)) return;
    /* Only while the menu has one's own pattern. */
    u32 kind;
    memcpy(&kind, ram + pattern.at + 0xEC, 4);
    if (kind - RAM < CODE && ram[kind - RAM] == 4) ours(nds, 0, 1);
}

bool sight::designs(NDS &nds) {
    /* The frames around the first four and the last four, on the layer that has the page. */
    static const u16 FIRST[] = {0x1040, 0x1041, 0x1042, 0x1042, 0x1042, 0x1043, 0x1011};
    const auto &screen = nds.GPU.GPU2D_B;
    if (!(screen.DispCnt & 1 << 11) || screen.BGCnt[3] != 0x0F02) return false;
    for (const auto &[row, column] : {std::pair(13, 2), std::pair(18, 4)})
        for (int i = 0; i < 27; i++)
            if (nds.GPU.ReadVRAM_BBG<u16>(0x06200000 + 0x7800 + (row * 32 + column + i) * 2) != FIRST[i % 7]) return false;
    return true;
}
