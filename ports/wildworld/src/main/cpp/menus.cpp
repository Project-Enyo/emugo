#include "menus.h"

#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <zlib.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

#include "icons.h"
#include "melonds_gles.h"
#include "signs.h"
#include "trace.h"

namespace menus {
namespace {
constexpr int SMALLEST = 3, LARGEST = 6, THREADS = 3;
constexpr size_t MOST = 160 << 20; /* bytes of textures */
constexpr size_t MOST_WAITING = 48;
constexpr uint32_t OLD = 600;

struct Picture {
    uint64_t hash;
    uint32_t number;
    std::vector<uint32_t> pixels; /* the DS's, then those that are done */
    int width, height, size, item;
    bool whole;
    std::atomic<bool> done{false};
    GLuint texture = 0;
    uint32_t used = 0;
};

std::unordered_map<uint64_t, std::shared_ptr<Picture>> pictures;
std::unordered_map<uint32_t, std::shared_ptr<Picture>> numbers;
uint32_t last_number, now;
size_t bytes;
int scale = 4;

std::mutex lock;
std::condition_variable wake;
std::deque<std::shared_ptr<Picture>> waiting;
std::atomic<bool> any;
bool any_lost;

/* What took long is kept in a file, for the next time that the game runs. */
struct Kept {
    uint64_t hash;
    int32_t width, height, size;
    uint32_t runs, packed; /* so many runs of a color, in so many bytes */
};
constexpr size_t MOST_KEPT = 24 << 20;
constexpr double LONG = 0.004; /* seconds */
std::mutex kept_lock;
std::string kept_path;
std::unordered_map<uint64_t, std::pair<Kept, std::vector<uint8_t>>> kept;
size_t kept_bytes;

void read_kept() {
    std::lock_guard<std::mutex> hold(kept_lock);
    FILE *file = fopen(kept_path.c_str(), "rb");
    if (!file) return;
    Kept one;
    long good = 0;
    while (fread(&one, sizeof(one), 1, file) == 1 && one.packed <= MOST_KEPT) {
        std::vector<uint8_t> data(one.packed);
        if (fread(data.data(), 1, data.size(), file) != data.size()) break;
        kept_bytes += sizeof(one) + data.size();
        kept[one.hash] = {one, std::move(data)};
        good = ftell(file);
    }
    fseek(file, 0, SEEK_END);
    const bool whole = ftell(file) == good;
    fclose(file);
    /* The last one was not written to its end. */
    if (!whole && truncate(kept_path.c_str(), good) != 0) remove(kept_path.c_str());
}

/* Empty if there is none. */
std::vector<uint32_t> take_kept(const Picture &picture) {
    std::pair<Kept, std::vector<uint8_t>> from;
    {
        std::lock_guard<std::mutex> hold(kept_lock);
        const auto there = kept.find(picture.hash);
        if (there == kept.end()) return {};
        from = there->second;
    }
    const Kept &one = from.first;
    const size_t count = size_t(picture.width) * picture.height * picture.size * picture.size;
    if (one.width != picture.width || one.height != picture.height || one.size != picture.size || one.runs > count) return {};
    std::vector<uint32_t> runs(size_t(one.runs) * 2), out;
    uLongf bytes = runs.size() * 4;
    if (uncompress(reinterpret_cast<Bytef *>(runs.data()), &bytes, from.second.data(), from.second.size()) != Z_OK || bytes != runs.size() * 4)
        return {};
    out.reserve(count);
    for (size_t i = 0; i < runs.size(); i += 2) {
        if (runs[i] > count - out.size()) return {};
        out.insert(out.end(), runs[i], runs[i + 1]);
    }
    if (out.size() != count) return {};
    return out;
}

void keep(const Picture &picture, const std::vector<uint32_t> &pixels) {
    std::vector<uint32_t> runs;
    for (uint32_t color : pixels) {
        if (runs.empty() || runs.back() != color) runs.insert(runs.end(), {0, color});
        runs[runs.size() - 2]++;
    }
    uLongf bytes = compressBound(runs.size() * 4);
    std::vector<uint8_t> data(sizeof(Kept) + bytes);
    if (compress2(data.data() + sizeof(Kept), &bytes, reinterpret_cast<const Bytef *>(runs.data()), runs.size() * 4, 1) != Z_OK) return;
    const Kept one{picture.hash, picture.width, picture.height, picture.size, uint32_t(runs.size() / 2), uint32_t(bytes)};
    memcpy(data.data(), &one, sizeof(one));
    data.resize(sizeof(one) + bytes);
    std::lock_guard<std::mutex> hold(kept_lock);
    if (kept_path.empty() || kept.count(picture.hash) || kept_bytes + data.size() > MOST_KEPT) return;
    FILE *file = fopen(kept_path.c_str(), "ab");
    if (!file) return;
    fwrite(data.data(), 1, data.size(), file);
    fclose(file);
    kept_bytes += data.size();
    kept[picture.hash] = {one, std::vector<uint8_t>(data.begin() + sizeof(one), data.end())};
}

std::vector<uint32_t> redraw(const uint32_t *pixels, int w, int h, int size) {
    const std::vector<signs::Found> all = signs::find(pixels, w, h);
    if (all.empty()) return trace::enlarge(pixels, w, h, size);
    std::vector<uint32_t> rest(pixels, pixels + size_t(w) * h);
    signs::remove(rest.data(), w, h, all);
    std::vector<uint32_t> out = trace::enlarge(rest.data(), w, h, size);
    signs::draw(out, pixels, w, h, size, all);
    return out;
}

/* A layer goes on with its other side, and so do the borders in it. */
std::vector<uint32_t> enlarge(const Picture &from) {
    constexpr int MORE = 16;
    const int w = from.width, h = from.height, size = from.size;
    if (from.item >= 0)
        if (std::vector<uint32_t> own = icons::draw(from.item, from.pixels.data(), size); !own.empty()) return own;
    if (w < 256 || h < 256 || w % 256 || h % 256) return redraw(from.pixels.data(), w, h, size);
    const int across = w + MORE * 2, down = h + MORE * 2;
    std::vector<uint32_t> more(across * down), out(size_t(w) * h * size * size);
    for (int y = 0; y < down; y++)
        for (int x = 0; x < across; x++) more[y * across + x] = from.pixels[(y + h - MORE) % h * w + (x + w - MORE) % w];
    more = redraw(more.data(), across, down, size);
    for (int y = 0; y < h * size; y++) {
        const uint32_t *row = &more[(size_t(y) + MORE * size) * across * size + MORE * size];
        std::copy(row, row + w * size, &out[size_t(y) * w * size]);
    }
    return out;
}

void work() {
    for (;;) {
        std::shared_ptr<Picture> next;
        {
            std::unique_lock<std::mutex> hold(lock);
            wake.wait(hold, [] { return !waiting.empty(); });
            /* What was asked for last is what is on the display now. */
            next = waiting.back();
            waiting.pop_back();
        }
        std::vector<uint32_t> pixels = take_kept(*next);
        const auto start = std::chrono::steady_clock::now();
        const bool is_new = pixels.empty();
        if (is_new) pixels = enlarge(*next);
        const bool slow = is_new && std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count() > LONG;
        /* It is on the display before it is in the file. */
        std::vector<uint32_t> copy;
        if (slow) copy = pixels;
        next->pixels = std::move(pixels);
        next->done = true;
        any = true;
        if (slow) keep(*next, copy);
    }
}

/* Those that have not been drawn for so many pictures of the game. */
void forget(uint32_t age) {
    for (auto it = pictures.begin(); it != pictures.end();) {
        Picture &p = *it->second;
        if (!p.done || now - p.used < age) {
            ++it;
            continue;
        }
        if (p.texture) {
            glDeleteTextures(1, &p.texture);
            bytes -= size_t(p.width) * p.height * p.size * p.size * 4;
        }
        numbers.erase(p.number);
        it = pictures.erase(it);
    }
}
}

void start(const char *path) {
    kept_path = path;
    std::thread(read_kept).detach();
}

uint32_t find(const uint8_t *pixels, int width, int height, const uint16_t *palette, const uint16_t *behind) {
    uint64_t hash = 0xCBF29CE484222325;
    auto mix = [&](uint64_t value) {
        hash = (hash ^ value) * 0x100000001B3;
        hash ^= hash >> 29;
    };
    mix(uint64_t(width) << 32 | height << 8 | scale);
    bool used[256] = {};
    const size_t count = size_t(width) * height;
    for (size_t i = 0; i < count; i += 8) {
        uint64_t value;
        memcpy(&value, pixels + i, 8);
        mix(value);
    }
    for (size_t i = 0; i < count; i += 4) {
        uint64_t value;
        memcpy(&value, behind + i, 8);
        mix(value);
    }
    for (size_t i = 0; i < count; i++) used[pixels[i]] = true;
    auto color = [](uint16_t from) {
        uint32_t out = 0;
        for (int c = 0; c < 3; c++) out |= ((from >> (c * 5)) & 31) * 8 << (c * 8);
        return out;
    };
    uint32_t colors[256] = {};
    for (int i = 1; i < 256; i++) {
        if (!used[i]) continue;
        mix(uint64_t(i) << 16 | palette[i]);
        colors[i] = 0xFF000000 | color(palette[i]);
    }
    for (uint32_t age : {OLD, OLD / 10})
        if (bytes > MOST) forget(age);
    std::shared_ptr<Picture> &there = pictures[hash];
    if (!there) {
        static bool started;
        if (!started) {
            started = true;
            for (int i = 0; i < THREADS; i++) std::thread(work).detach();
        }
        there = std::make_shared<Picture>();
        there->hash = hash;
        there->used = now;
        there->number = ++last_number;
        there->width = width;
        there->height = height;
        there->size = scale;
        there->whole = !used[0];
        there->item = icons::find(pixels, width, height);
        there->pixels.resize(count);
        for (size_t i = 0; i < count; i++)
            there->pixels[i] = pixels[i] ? colors[pixels[i]] : behind[i] >> 15 ? trace::SEEN_THROUGH | color(behind[i]) : 0;
        numbers[there->number] = there;
        std::lock_guard<std::mutex> hold(lock);
        waiting.push_back(there);
        /* What moves fast is gone before its turn. */
        if (waiting.size() > MOST_WAITING) {
            const std::shared_ptr<Picture> old = waiting.front();
            waiting.pop_front();
            numbers.erase(old->number);
            pictures.erase(old->hash);
        }
        wake.notify_one();
        return 0;
    }
    if (!there->done) return 0;
    there->used = now;
    if (!there->texture) {
        glActiveTexture(GL_TEXTURE0);
        glGenTextures(1, &there->texture);
        glBindTexture(GL_TEXTURE_2D, there->texture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width * there->size, height * there->size, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                     there->pixels.data());
        for (GLenum side : {GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER}) glTexParameteri(GL_TEXTURE_2D, side, GL_LINEAR);
        for (GLenum side : {GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T}) glTexParameteri(GL_TEXTURE_2D, side, GL_CLAMP_TO_EDGE);
        bytes += there->pixels.size() * 4;
        there->pixels = {};
    }
    return there->number;
}

bool news() {
    now++;
    return any.exchange(false);
}

bool lost() { return std::exchange(any_lost, false); }

unsigned texture(uint32_t picture) {
    auto there = numbers.find(picture);
    if (there == numbers.end()) {
        any_lost = true;
        return 0;
    }
    there->second->used = now;
    return there->second->texture;
}

bool whole(uint32_t picture) {
    auto there = numbers.find(picture);
    return there != numbers.end() && there->second->whole;
}

void set_scale(float wanted) {
    scale = std::min(std::max(int(wanted + 0.95f), SMALLEST), LARGEST);
}
}
