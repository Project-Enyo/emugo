#include "rom.h"

#include <string.h>

#include <algorithm>

namespace rom {
uint32_t number(const std::vector<uint8_t> &data, size_t at, int bytes) {
    uint32_t out = 0;
    for (int i = 0; i < bytes && at + i < data.size(); i++) out |= uint32_t(data[at + i]) << (i * 8);
    return out;
}

uint32_t entry(const std::vector<uint8_t> &rom, std::string path) {
    const uint32_t names = number(rom, 0x40, 4), places = number(rom, 0x48, 4);
    uint32_t folder = 0;
    for (;;) {
        size_t slash = path.find('/');
        std::string part = path.substr(0, slash);
        size_t at = names + number(rom, names + folder * 8, 4);
        uint32_t id = number(rom, names + folder * 8 + 4, 2);
        for (bool found = false; !found;) {
            uint32_t kind = number(rom, at++, 1), length = kind & 127;
            if (!kind || at + length > rom.size()) return 0;
            bool same = std::string(rom.begin() + at, rom.begin() + at + length) == part;
            at += length;
            if (kind & 128) {
                if (same && slash != std::string::npos) {
                    folder = number(rom, at, 2) & 0xFFF;
                    found = true;
                }
                at += 2;
            } else {
                if (same && slash == std::string::npos) return places + id * 8;
                id++;
            }
        }
        path = path.substr(slash + 1);
    }
}

std::vector<uint8_t> file(const std::vector<uint8_t> &rom, std::string path) {
    const uint32_t at = entry(rom, path);
    if (!at) return {};
    const uint32_t from = number(rom, at, 4), to = number(rom, at + 4, 4);
    if (from > to || to > rom.size()) return {};
    return {rom.begin() + from, rom.begin() + to};
}

bool replace(std::vector<uint8_t> &rom, std::string path, const std::vector<uint8_t> &file) {
    const uint32_t at = entry(rom, path);
    if (!at) return false;
    uint32_t from = number(rom, at, 4);
    const uint32_t to = number(rom, at + 4, 4);
    if (from >= to || to > rom.size()) return false;
    /* The next file may begin where this one ends: a longer one goes behind all of them. */
    if (file.size() > to - from) {
        size_t end = rom.size();
        while (end > to && (rom[end - 1] == 0xFF || !rom[end - 1])) end--;
        end = std::max<size_t>(end, number(rom, 0x80, 4) + 0x88);
        const uint32_t files = number(rom, 0x48, 4), size = number(rom, 0x4C, 4);
        for (uint32_t i = 4; i < size && files + i + 4 <= rom.size(); i += 8) end = std::max<size_t>(end, number(rom, files + i, 4));
        from = uint32_t((end + 1023) & ~size_t(511));
        const size_t most = size_t(0x20000) << number(rom, 0x14, 1);
        if (from + file.size() > most) return false;
        if (rom.size() < from + file.size()) rom.resize(from + file.size(), 0xFF);
    }
    if (from + file.size() > rom.size()) return false;
    std::copy(file.begin(), file.end(), rom.begin() + from);
    for (int i = 0; i < 4; i++) {
        rom[at + i] = uint8_t(from >> i * 8);
        rom[at + 4 + i] = uint8_t((from + file.size()) >> i * 8);
    }
    return true;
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
