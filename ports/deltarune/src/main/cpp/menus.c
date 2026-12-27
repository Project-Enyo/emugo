// Takes the entries that end the program out of the game's menus: that is what EmuGo!'s own menu is
// for. The game leaves them out on consoles by itself, so all it takes is to turn around its
// questions whether it runs on one, in the copy of its code in memory.
#include "data_win.h"
#include "log.h"
#include "vm.h"

#include <string.h>

#define ANY 0u // stands for the variable that an instruction names

typedef struct {
    const char* code;  // the event it is in
    uint32_t find[7];  // instructions
    int length, at;    // which of them to change
    uint32_t to, mask; // the bits under mask become these
} Change;

static const Change CHANGES[] = {
    // if (global.is_console == 1) CANQUIT = 0;
    {"gml_Object_DEVICE_MENU_Create_0",
     {0xC205FFFB, ANY, 0x840F0001, 0x15520300, 0xB8000004, 0x840F0000, 0x4525FFFF}, 7, 2, 0x840F0000, 0xFFFFFFFF},
    // Chapter 1 asks again: if (!global.is_console) shows the text, and if (global.is_console) skips it.
    {"gml_Object_DEVICE_MENU_Draw_0", {0xC205FFFB, ANY, 0x07450000, 0x12040000, 0xB8000034}, 5, 4, 0xB7000000, 0xFF000000},
    {"gml_Object_DEVICE_MENU_Step_0", {0xC205FFFB, ANY, 0x07450000, 0xB8000011, 0x840FFFFF, 0x840F0000}, 6, 3, 0xB7000000, 0xFF000000},
    // The chapter selection: if (!global.is_console) adds "Quit".
    {"gml_Object_obj_screen_select_footer_Create_0", {0xC205FFFB, ANY, 0x07450000, 0x12040000, 0xB8000056}, 5, 4, 0xB7000000, 0xFF000000},
};

static uint32_t word(const uint8_t* p) {
    uint32_t value;
    memcpy(&value, p, 4);
    return value;
}

static int changeMenus(DataWin* data) {
    int changed = 0;
    for (uint32_t i = 0; i < data->code.count; i++) {
        CodeEntry* entry = &data->code.entries[i];
        if (!entry->present || entry->name == nullptr) continue;
        for (size_t c = 0; c < sizeof(CHANGES) / sizeof(*CHANGES); c++) {
            const Change* change = &CHANGES[c];
            if (strcmp(entry->name, change->code) != 0) continue;
            uint8_t* code = data->bytecodeBuffer + (entry->bytecodeAbsoluteOffset - data->bytecodeBufferBase);
            for (uint32_t at = 0; at + 4 * (uint32_t) change->length <= entry->length; at += 4) {
                bool same = true;
                for (int w = 0; same && w < change->length; w++)
                    same = change->find[w] == ANY || word(code + at + 4 * w) == change->find[w];
                if (!same) continue;
                uint8_t* target = code + at + 4 * change->at;
                uint32_t value = (word(target) & ~change->mask) | change->to;
                memcpy(target, &value, 4);
                changed++;
            }
        }
    }
    return changed;
}

// The linker sends Butterscotch's calls of VM_create here; see deltarune.cmake.
VMContext* __real_VM_create(DataWin* data);

VMContext* __wrap_VM_create(DataWin* data) {
    VMContext* vm = __real_VM_create(data);
    logInfo("Changed the menus in %d places\n", changeMenus(data));
    return vm;
}
