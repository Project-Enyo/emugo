/* Reads files out of a DS game's ROM. */
#pragma once

#include <stdint.h>

#include <string>
#include <vector>

namespace rom {
/* Little endian. What is beyond the end is 0. */
uint32_t number(const std::vector<uint8_t> &data, size_t at, int bytes);
/* Where the ROM says at which place the file with this path begins and ends, or 0. */
uint32_t entry(const std::vector<uint8_t> &rom, std::string path);
/* A file by its path, or nothing. */
std::vector<uint8_t> file(const std::vector<uint8_t> &rom, std::string path);
/* Another file in its place. One that is too large for that goes to the ROM's end. */
bool replace(std::vector<uint8_t> &rom, std::string path, const std::vector<uint8_t> &file);
/* As it is if it is not packed. */
std::vector<uint8_t> unpacked(const std::vector<uint8_t> &in);
}
