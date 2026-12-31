/* Changes what the game's people say: its files of texts (.bmg), as they are in the ROM. */
#pragma once

#include <stdint.h>

#include <array>
#include <string>
#include <vector>

namespace talk {
/* What comes after a text: no other one, or the player's choice does. */
constexpr int NONE = 0xFF;

/* The texts are in the game's own (Western) characters, with its commands in between. */
class File {
    std::string entries, texts, head, data, tail;

public:
    bool read(const std::vector<uint8_t> &packed);
    std::vector<uint8_t> write() const;
    int count() const;
    std::string text(int n) const;
    void change(int n, const std::string &text);
    void follow(int n, int next);
    /* The box with the choices covers the right of a page's first lines. Where it would cover words, the lines end
     * elsewhere. The width of each letter, with the space after it, and the texts that the game itself gives a menu, with
     * the lines and the width of that. */
    void uncover(const std::array<int, 256> &widths, const std::vector<int> &menus = {}, int lines = 0, int menu = 0);
    /* One more, with all else as that of another one. Out: its number. */
    int add(const std::string &text, int like);
};
}
