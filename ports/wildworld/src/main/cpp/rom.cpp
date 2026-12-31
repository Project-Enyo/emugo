#include "rom.h"

#include <string.h>

namespace rom {
uint32_t number(const std::vector<uint8_t> &data, size_t at, int bytes) {
    uint32_t out = 0;
    for (int i = 0; i < bytes && at + i < data.size(); i++) out |= uint32_t(data[at + i]) << (i * 8);
    return out;
}

std::vector<uint8_t> file(const std::vector<uint8_t> &rom, std::string path) {
    const uint32_t names = number(rom, 0x40, 4), places = number(rom, 0x48, 4);
    uint32_t folder = 0;
    for (;;) {
        size_t slash = path.find('/');
        std::string part = path.substr(0, slash);
        size_t at = names + number(rom, names + folder * 8, 4);
        uint32_t id = number(rom, names + folder * 8 + 4, 2);
        for (bool found = false; !found;) {
            uint32_t kind = number(rom, at++, 1), length = kind & 127;
            if (!kind || at + length > rom.size()) return {};
            bool same = std::string(rom.begin() + at, rom.begin() + at + length) == part;
            at += length;
            if (kind & 128) {
                if (same && slash != std::string::npos) {
                    folder = number(rom, at, 2) & 0xFFF;
                    found = true;
                }
                at += 2;
            } else {
                if (same && slash == std::string::npos) {
                    uint32_t from = number(rom, places + id * 8, 4), to = number(rom, places + id * 8 + 4, 4);
                    if (from > to || to > rom.size()) return {};
                    return {rom.begin() + from, rom.begin() + to};
                }
                id++;
            }
        }
        path = path.substr(slash + 1);
    }
}

std::vector<uint8_t> unpacked(const std::vector<uint8_t> &in) {
    if (in.size() < 8 || memcmp(in.data(), "LZ77", 4) != 0) return in;
    size_t size = number(in, 4, 4) >> 8, at = 8;
    std::vector<uint8_t> out;
    while (out.size() < size && at < in.size()) {
        uint8_t kinds = in[at++];
        for (int i = 0; i < 8 && out.size() < size && at < in.size(); i++) {
            if (!(kinds & 128 >> i)) {
                out.push_back(in[at++]);
                continue;
            }
            if (at + 1 >= in.size()) return {};
            uint32_t back = (in[at] << 8 | in[at + 1]) & 0xFFF, count = (in[at] >> 4) + 3;
            at += 2;
            if (back + 1 > out.size()) return {};
            while (count--) out.push_back(out[out.size() - back - 1]);
        }
    }
    return out;
}
}
