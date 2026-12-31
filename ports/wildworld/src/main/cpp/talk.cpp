#include "talk.h"

#include <string.h>

#include <algorithm>

#include "rom.h"

namespace talk {
namespace {
constexpr size_t BLOCK = 4096;

/* A file as the game packs its texts: the ends of blocks of 4 KB, each packed for itself. */
std::string unpack(const std::vector<uint8_t> &in) {
    std::string out;
    if (in.size() < 8 || memcmp(in.data(), "LZ77\xF7", 5) != 0) return out;
    const size_t size = rom::number(in, 5, 3), blocks = (size + BLOCK - 1) / BLOCK, first = 8 + blocks * 2;
    for (size_t i = 0; i < blocks; i++) {
        size_t at = first + (i ? rom::number(in, 6 + i * 2, 2) : 0);
        const size_t start = out.size(), length = std::min(size - start, BLOCK);
        /* One that is not packed says 4 KB even if it has less. */
        const bool packed = rom::number(in, at, 1) == 0x10;
        if (packed && rom::number(in, at + 1, 3) != length) return {};
        at += 4;
        for (int bit = 8, kinds = 0; out.size() < start + length;) {
            if (at >= in.size()) return {};
            if (packed && bit == 8) {
                kinds = in[at++];
                bit = 0;
                continue;
            }
            if (!packed || !(kinds & 128 >> bit++)) {
                out.push_back(char(in[at++]));
                continue;
            }
            const uint32_t pair = rom::number(in, at, 1) << 8 | rom::number(in, at + 1, 1), back = (pair & 0xFFF) + 1;
            at += 2;
            if (back > out.size() - start) return {};
            for (uint32_t n = (pair >> 12) + 3; n > 0; n--) out.push_back(out[out.size() - back]);
        }
    }
    return out.size() == size ? out : std::string();
}

std::vector<uint8_t> pack(const std::string &in) {
    const size_t blocks = (in.size() + BLOCK - 1) / BLOCK;
    std::vector<uint8_t> out = {'L', 'Z', '7', '7', 0xF7, uint8_t(in.size()), uint8_t(in.size() >> 8), uint8_t(in.size() >> 16)};
    out.resize(8 + blocks * 2);
    const size_t first = out.size();
    for (size_t i = 0; i < blocks; i++) {
        const size_t start = i * BLOCK, end = std::min(start + BLOCK, in.size());
        for (size_t v : {size_t(0x10), end - start, (end - start) >> 8, size_t(0)}) out.push_back(uint8_t(v));
        size_t kinds = 0;
        int bit = 8;
        for (size_t at = start; at < end; bit++) {
            if (bit == 8) {
                kinds = out.size();
                out.push_back(0);
                bit = 0;
            }
            size_t best = 0, back = 0;
            for (size_t from = start; from + 1 < at && best < 18; from++) {
                size_t n = 0;
                while (n < 18 && at + n < end && in[from + n] == in[at + n]) n++;
                if (n > best) best = n, back = at - from - 1;
            }
            if (best < 3) {
                out.push_back(uint8_t(in[at++]));
                continue;
            }
            out[kinds] |= 128 >> bit;
            out.push_back(uint8_t((best - 3) << 4 | back >> 8));
            out.push_back(uint8_t(back));
            at += best;
        }
        while (out.size() % 4) out.push_back(0);
        const size_t length = out.size() - first;
        out[8 + i * 2] = uint8_t(length);
        out[9 + i * 2] = uint8_t(length >> 8);
    }
    return out;
}

uint32_t number(const std::string &in, size_t at, int bytes) {
    uint32_t out = 0;
    for (int i = 0; i < bytes && at + i < in.size(); i++) out |= uint32_t(uint8_t(in[at + i])) << i * 8;
    return out;
}

void set(std::string &out, size_t at, uint32_t value) {
    for (int i = 0; i < 4; i++) out[at + i] = char(value >> i * 8);
}

/* The file's two parts: where the texts are, each entry with a length of 12, and the texts. */
constexpr size_t INDEX = 32, ENTRIES = INDEX + 16;
constexpr int ENTRY = 12, NEXT = 8;

/* A command is this, its length with it, and what it is: a name or a time, or what the player can choose. */
constexpr char COMMAND = 0x1A, NAMES = 4, CHOOSES = 2;
constexpr int LINES = 3; /* of a page */
/* In pixels: where the text begins, what fits beside the arrow at least, where the box ends, and what is around its longest line. */
constexpr int TEXT_LEFT = 48, TEXT_WIDTH = 162, BOX_RIGHT = 251, BOX_BORDER = 32;

size_t length(const std::string &text, size_t at) {
    return text[at] == COMMAND ? std::max(number(text, at + 1, 1), 1u) : 1;
}

/* The longest that a name can be, as nobody knows it yet. */
int width_of(const std::string &text, const std::array<int, 256> &widths) {
    int out = 0;
    for (size_t i = 0; i < text.size(); i += length(text, i)) {
        if (text[i] != COMMAND) out += widths[uint8_t(text[i])];
        else if (text[i + 2] == NAMES) {
            const uint32_t which = number(text, i + 3, 1);
            out += which == 0 || which == 3 || which == 5 ? 56 : which == 4 ? 24 : 14;
        }
    }
    return out;
}

std::vector<std::string> split(const std::string &text) {
    std::vector<std::string> out(1);
    for (size_t i = 0, n; i < text.size(); i += n) {
        n = length(text, i);
        if (text[i] == '\n') out.emplace_back();
        else out.back() += text.substr(i, n);
    }
    return out;
}

bool ends(const std::string &sentence) {
    char last = 0;
    for (size_t i = 0; i < sentence.size(); i += length(sentence, i))
        if (sentence[i] != COMMAND) last = sentence[i];
    return last == '.' || last == '!' || last == '?';
}

/* A word that goes on in the next line is one. Out: before which words a line has begun after the end of a sentence. */
std::vector<std::string> words_of(const std::vector<std::string> &lines, const std::array<int, 256> &widths, std::vector<size_t> &sentences) {
    std::vector<std::string> out;
    std::string word;
    auto end = [&] {
        if (!width_of(word, widths)) return;
        out.push_back(word);
        word.clear();
    };
    auto small = [](char c) { return (c >= 'a' && c <= 'z') || uint8_t(c) >= 0xDF; };
    for (size_t l = 0; l < lines.size(); l++) {
        const std::string &line = lines[l];
        for (size_t i = 0, n; i < line.size(); i += n) {
            n = length(line, i);
            if (line[i] == ' ') end();
            else word += line.substr(i, n);
        }
        const size_t last = word.size();
        if (last > 1 && word[last - 1] == '-' && small(word[last - 2]) && l + 1 < lines.size() && !lines[l + 1].empty() && small(lines[l + 1][0])) word.pop_back();
        else end();
        if (word.empty() && ends(out.empty() ? word : out.back())) sentences.push_back(out.size());
    }
    if (!word.empty() && !out.empty()) out.back() += word;
    return out;
}
}

bool File::read(const std::vector<uint8_t> &packed) {
    const std::string file = unpack(packed);
    if (file.size() < ENTRIES || file.compare(0, 8, "MESGbmg1") != 0 || file.compare(INDEX, 4, "INF1") != 0 || number(file, INDEX + 10, 2) != ENTRY)
        return false;
    const size_t many = number(file, INDEX + 8, 2), at = INDEX + number(file, INDEX + 4, 4);
    if (at + 8 > file.size() || file.compare(at, 4, "DAT1") != 0) return false;
    const size_t size = number(file, at + 4, 4), after = at + size;
    if (size < 8 || after > file.size() || ENTRIES + many * ENTRY > at) return false;
    head = file.substr(0, ENTRIES);
    entries = file.substr(ENTRIES, many * ENTRY);
    data = file.substr(at, 8);
    texts = file.substr(at + 8, size - 8);
    tail = file.substr(after);
    while (!texts.empty() && !texts.back()) texts.pop_back();
    texts += '\0';
    return true;
}

std::vector<uint8_t> File::write() const {
    auto filled = [](std::string part, size_t before) {
        part.resize(((part.size() + before + 31) & ~size_t(31)) - before);
        return part;
    };
    const std::string index = filled(entries, 16), all = filled(texts, 8);
    std::string out = head + index + data + all + tail;
    out[INDEX + 8] = char(count());
    out[INDEX + 9] = char(count() >> 8);
    set(out, INDEX + 4, uint32_t(index.size() + 16));
    set(out, ENTRIES + index.size() + 4, uint32_t(all.size() + 8));
    set(out, 8, uint32_t(out.size()));
    return pack(out);
}

int File::count() const { return int(entries.size() / ENTRY); }

/* It ends with a zero that is not part of a command. */
std::string File::text(int n) const {
    const size_t at = number(entries, n * ENTRY, 4);
    size_t end = at;
    while (end < texts.size() && texts[end]) end += texts[end] == 0x1A ? std::max(number(texts, end + 1, 1), 1u) : 1;
    return end < texts.size() ? texts.substr(at, end - at) : std::string();
}

/* All stay in their order: the game takes the next one's place for the end of a text. */
void File::change(int n, const std::string &text) {
    const uint32_t at = number(entries, n * ENTRY, 4), size = uint32_t(this->text(n).size());
    texts.replace(at, size, text);
    for (int i = 0; i < count(); i++) {
        const uint32_t other = number(entries, i * ENTRY, 4);
        if (other > at) set(entries, i * ENTRY, uint32_t(other + text.size() - size));
    }
}

void File::uncover(const std::array<int, 256> &widths, const std::vector<int> &menus, int menu_lines, int menu) {
    int widest = TEXT_WIDTH;
    for (int n = 0; n < count(); n++)
        for (const std::string &line : split(text(n))) widest = std::max(widest, width_of(line, widths));
    for (int n = 0; n < count(); n++) {
        const std::string own = text(n);
        size_t chooses = 0;
        while (chooses < own.size() && (own[chooses] != COMMAND || own[chooses + 2] != CHOOSES)) chooses += length(own, chooses);
        const bool has_menu = std::find(menus.begin(), menus.end(), n) != menus.end();
        if (chooses >= own.size() && !has_menu) continue;
        int choices = has_menu ? menu_lines : 0, longest = has_menu ? menu : 0;
        for (const std::string &line : split(own.substr(chooses)))
            if (const int width = width_of(line, widths)) {
                choices++;
                longest = std::max(longest, width);
            }
        const int covered = choices > 2 ? 2 : 1, beside = BOX_RIGHT - BOX_BORDER - longest - TEXT_LEFT;
        const std::vector<std::string> all = split(own.substr(0, chooses));
        const size_t page = (all.size() - 1) / LINES * LINES;
        const std::vector<std::string> lines(all.begin() + page, all.end());
        bool free = true;
        for (int i = 0; i < covered && i < int(lines.size()); i++) free &= width_of(lines[i], widths) <= beside;
        if (free) continue;
        std::vector<size_t> sentences;
        const std::vector<std::string> words = words_of(lines, widths, sentences);
        /* In as few lines as there can be, or nothing if these are too many. */
        auto wrap = [&](size_t from, size_t to, int narrow, bool keep) {
            std::vector<std::string> out(1);
            for (size_t i = from; i < to; i++) {
                std::string &line = out.back();
                const std::string longer = line.empty() ? words[i] : line + " " + words[i];
                const bool begins = keep && i > from && std::find(sentences.begin(), sentences.end(), i) != sentences.end();
                if (!begins && width_of(longer, widths) <= (int(out.size()) <= narrow ? beside : widest)) line = longer;
                else out.push_back(words[i]);
            }
            for (int i = 0; i < int(out.size()); i++)
                if (i >= LINES || width_of(out[i], widths) > (i < narrow ? beside : widest)) return std::vector<std::string>();
            return out;
        };
        /* If it is too long now, the first words have a page of their own, best up to the end of a sentence, or else about half of them. */
        for (bool sentence : {true, false}) {
            bool done = false;
            for (size_t i = 0; i < words.size() * 2 && !done; i++) {
                const size_t half = words.size() / 2, first = sentence ? i : i % 2 ? half + (i + 1) / 2 : half - i / 2;
                if (first >= words.size()) continue;
                if (first && sentence && !ends(words[first - 1])) continue;
                auto now = wrap(first, words.size(), covered, true);
                if (now.empty()) now = wrap(first, words.size(), covered, false);
                const auto before = first ? wrap(0, first, 0, false) : std::vector<std::string>();
                if (now.empty() || (first && before.empty())) continue;
                std::string out;
                for (size_t i = 0; i < page; i++) out += all[i] + '\n';
                for (size_t i = 0; first && i < size_t(LINES); i++) out += (i < before.size() ? before[i] : "") + '\n';
                for (size_t i = 0; i < now.size(); i++) out += (i ? "\n" : "") + now[i];
                change(n, out + own.substr(chooses));
                done = true;
            }
            if (done) break;
        }
    }
}

void File::follow(int n, int next) { entries[n * ENTRY + NEXT] = char(next); }

int File::add(const std::string &text, int like) {
    const int n = count();
    entries += entries.substr(like * ENTRY, ENTRY);
    set(entries, n * ENTRY, uint32_t(texts.size()));
    texts += text + '\0';
    return n;
}
}
