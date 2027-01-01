#include <stdlib.h>
/* Animal Crossing: Wild World on melonDS. The game runs one picture of the DS per picture of the
 * display; the sound follows by a speed that nobody hears. */
#include "game.h"

#ifdef __ANDROID__
#include <dlfcn.h>
#include <errno.h>
#include <sched.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <thread>
#endif
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <algorithm>
#include <chrono>
#include <fstream>
#include <memory>
#include <random>
#include <string>
#include <vector>

#include "Args.h"
#include "GPU_OpenGL.h"
#include "GPU_Soft.h"
#include "NDS.h"
#include "NDSCart.h"
#include "RTC.h"
#include "SPI_Firmware.h"
#include "Savestate.h"
#include "clipboard.h"
#include "icons.h"
#include "caution.h"
#include "chat.h"
#include "letters.h"
#include "looks.h"
#include "menus.h"
#include "screens.h"
#include "shapes.h"
#include "sight.h"
#include "tutorial.h"
#include "visit.h"

// After melonDS, whose types it does not share.
#include "SDL.h"
#include "port.h"

using namespace melonDS;
using Clock = std::chrono::steady_clock;


#ifdef COUNT_CALLS
extern "C" void __llvm_profile_set_filename(const char *);
extern "C" int __llvm_profile_write_file();
#endif

namespace {
constexpr int SOUND_RATE = 48000;
/* A little shorter than a picture of a 60 Hz display, whose rhythm then sets the pace. */
constexpr double PICTURE = 1 / 60.2;
/* What a display may take longer than that for each picture without the game being late: down to 59.8 Hz. */
constexpr double SLACK = 0.00011;
constexpr int MOST_HIDDEN = 4; /* pictures in a row */
constexpr double SOUND_ENDS = 0.028, SOUND_LOW = 0.045, SOUND_SAFE = 0.055; /* seconds: the sound goes on whatever becomes of the pictures */
constexpr int MAX_SIZE = 5, FIRST_SIZE = 3, SMALL_SIZE = 2;

std::string home, saves, save_path;
std::vector<u8> save_data;
bool save_changed;
bool firmware_changed;
uint32_t buttons;
int16_t axes[PAD_AXES];

std::vector<u8> read(const std::string &path) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    std::vector<u8> out(in ? size_t(in.tellg()) : 0);
    in.seekg(0);
    in.read(reinterpret_cast<char *>(out.data()), out.size());
    out.resize(in ? out.size() : 0);
    return out;
}

/* Never leaves half a file behind. */
void write(const std::string &path, const void *data, size_t size) {
    std::string part = path + ".part";
    std::ofstream out(part, std::ios::binary);
    out.write(static_cast<const char *>(data), size);
    out.close();
    if (!out || rename(part.c_str(), path.c_str()) != 0) SDL_Log("Cannot write %s", path.c_str());
}

/* What a DS keeps besides the game: its language, and the identity that the game knows it by. */
Firmware make_firmware() {
    Firmware firmware(0);
    std::vector<u8> kept = read(saves + "/ds-settings.bin");
    if (kept.size() == firmware.Length()) {
        firmware = Firmware(kept.data(), kept.size());
    } else {
        std::random_device random;
        for (int i = 3; i < 6; i++) firmware.GetHeader().MacAddr[i] = u8(random());
        for (auto &user : firmware.GetUserData()) {
            constexpr char16_t NAME[] = u"EmuGo!";
            memset(user.Nickname, 0, sizeof(user.Nickname));
            memcpy(user.Nickname, NAME, 6 * sizeof(char16_t));
            user.NameLength = 6;
        }
        firmware_changed = true;
    }
    const char *language = getenv("WILDWORLD_LANGUAGE");
    if (language)
        for (auto &user : firmware.GetUserData()) user.Settings = (user.Settings & ~7) | (atoi(language) & 7);
    firmware.UpdateChecksums();
    return firmware;
}

/* The DS only knows a full and a low battery. The game says so when it is low, and that one had better save. */
void set_battery(NDS &nds) {
    PowerMan *power = nds.SPI.GetPowerMan();
    const bool okay = !screens::battery_low();
    if (power->GetBatteryLevelOkay() == okay) return;
    SDL_Log("Battery: %s", okay ? "okay" : "low");
    power->SetBatteryLevelOkay(okay);
}

void set_clock(NDS &nds) {
    time_t now = time(nullptr);
    tm local;
    localtime_r(&now, &local);
    nds.RTC.SetDateTime(local.tm_year + 1900, local.tm_mon + 1, local.tm_mday, local.tm_hour, local.tm_min, local.tm_sec);
}

std::unique_ptr<NDS> make_console() {
    const char *rom_path = getenv("WILDWORLD_ROM");
    std::vector<u8> rom = read(rom_path ? rom_path : "");
    if (!letters::load(rom)) SDL_Log("No font that is known");
    if (!shapes::load(rom)) SDL_Log("No bubbles that are known");
    if (!icons::load(rom)) SDL_Log("No items that are known");
    tutorial::offer(rom);
    looks::offer(rom);
    visit::offer(rom);
    save_path = saves + "/Animal Crossing Wild World.sav";
    std::vector<u8> save = read(save_path);

    NDSCart::NDSCartArgs cart_args;
    if (!save.empty()) {
        cart_args.SRAM = std::make_unique<u8[]>(save.size());
        memcpy(cart_args.SRAM.get(), save.data(), save.size());
        cart_args.SRAMLength = save.size();
    }
    auto cart = NDSCart::ParseROM(rom.data(), rom.size(), nullptr, std::move(cart_args));
    if (!cart) {
        SDL_Log("This is no ROM: %zu bytes", rom.size());
        return nullptr;
    }
    NDSArgs args;
    args.Firmware = make_firmware();
    args.OutputSampleRate = SOUND_RATE;
    JITArgs jit;
    jit.FastMemory = false; /* it saves nothing here, and needs signal handlers */
    args.JIT = jit;
    auto nds = std::make_unique<NDS>(std::move(args), nullptr);
    nds->SetNDSCart(std::move(cart));
    return nds;
}

/* ---- Speed ---- */

/* The game's thread waits for the display between its pictures. The system takes that for little to do and slows the
 * processor down, until pictures are late. Asking for more does not help everywhere (the Adreno 610 handhelds take the
 * hints and do nothing), so while there is little time to spare, something of the lowest priority fills the waiting on
 * the same core. It stops by itself while no pictures are made. */
class Haste {
public:
    ~Haste() {
#ifdef __ANDROID__
        ending = true;
        set(true);
        if (filler.joinable()) filler.join();
#endif
    }

    void start() {
#ifdef __ANDROID__
        /* Since Android 13 */
        void *android = dlopen("libandroid.so", RTLD_NOW);
        auto get = reinterpret_cast<void *(*)()>(dlsym(android, "APerformanceHint_getManager"));
        auto create = reinterpret_cast<void *(*)(void *, const int32_t *, size_t, int64_t)>(
            dlsym(android, "APerformanceHint_createSession"));
        report = reinterpret_cast<int (*)(void *, int64_t)>(dlsym(android, "APerformanceHint_reportActualWorkDuration"));
        thread = pid_t(syscall(SYS_gettid));
        if (get && create && report)
            if (void *manager = get()) session = create(manager, &thread, 1, int64_t(AIM * 1e9));

        beat = now();
        core = sched_getcpu();
        set(true);
        filler = std::thread([this] { fill(); });
#endif
    }

    /* A picture took that many seconds. */
    void took(double time) {
#ifdef __ANDROID__
        if (session && time > 0) report(session, int64_t(time * 1e9));
        beat = now();
        average += (time - average) * 0.05;
        core = sched_getcpu();
        if (full && average < 0.0055) set(false);
        else if (!full && average > 0.0095) set(true);
#endif
    }

private:
#ifdef __ANDROID__
    static constexpr double AIM = 0.010;

    static int64_t now() {
        return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now().time_since_epoch()).count();
    }

    void set(bool on) {
        full = on;
        std::lock_guard<std::mutex> lock(mutex);
        changed.notify_one();
    }

    void fill() {
        sched_param none = {};
        /* Otherwise it would be in the way. */
        if (sched_setscheduler(0, SCHED_IDLE, &none)) {
            SDL_Log("Speed: %s", strerror(errno));
            return;
        }
        for (int at = -1; !ending;) {
            if (full && now() - beat < 100) {
                /* To wherever the system moves the game. */
                if (const int to = core; to != at) {
                    cpu_set_t only;
                    CPU_ZERO(&only);
                    CPU_SET(to, &only);
                    sched_setaffinity(0, sizeof(only), &only);
                    at = to;
                }
                for (int i = 0; i < 20000; i++) asm volatile("" : : : "memory");
            } else {
                std::unique_lock<std::mutex> lock(mutex);
                changed.wait_for(lock, std::chrono::milliseconds(200));
            }
        }
    }

    pid_t thread = 0;
    void *session = nullptr;
    int (*report)(void *, int64_t) = nullptr;
    double average = 0.012;
    std::atomic<bool> full{false}, ending{false};
    std::atomic<int64_t> beat{0};
    std::atomic<int> core{0};
    std::mutex mutex;
    std::condition_variable changed;
    std::thread filler;
#endif
};

/* ---- Picture ---- */

int world(NDS &nds);

struct Picture {
    bool gl = false;
    int size = 1; /* until there is a world: the logos at the start have nothing to gain */
    int first = 1; /* the size for the world */
    bool begun = false;
    int kept = 0;  /* what the trial found, or 0 */
    GLuint texture = 0; /* for the pictures that the processor draws */

    void start(NDS &nds, int lines) {
        GLint major = 0, minor = 0;
        glGetIntegerv(GL_MAJOR_VERSION, &major);
        glGetIntegerv(GL_MINOR_VERSION, &minor);
        SDL_Log("%s, %s", glGetString(GL_RENDERER), glGetString(GL_VERSION));
        if (major * 10 + minor >= 32) nds.SetRenderer(std::make_unique<GLRenderer>(nds, false, true));
        gl = dynamic_cast<GLRenderer *>(&nds.GPU.GetRenderer()) != nullptr;
        if (gl) {
            /* On a large display fewer would show. */
            first = std::clamp(lines / screens::HEIGHT, FIRST_SIZE, MAX_SIZE);
            const int most = most_size();
            TexcacheOpenGLLoader::Large = first > FIRST_SIZE;
            if (FILE *file = fopen((home + "/pixels-14.txt").c_str(), "r")) {
                if (fscanf(file, "%d", &kept) == 1 && kept >= 1 && kept <= MAX_SIZE)
                    first = kept;
                else kept = 0;
                fclose(file);
            }
            /* There is nothing to find out then. */
            if (most < MAX_SIZE) first = kept = std::min(first, most);
        } else {
            glGenTextures(1, &texture);
            glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
            glTexStorage3D(GL_TEXTURE_2D_ARRAY, 1, GL_RGBA8, screens::WIDTH, screens::HEIGHT, 2);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_SWIZZLE_R, GL_BLUE);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_SWIZZLE_B, GL_RED);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        }
        apply(nds);
    }

    /* The small graphics chips of handhelds, up to the Adreno 620, have time for so much only. */
    static int most_size() {
        const char *name = reinterpret_cast<const char *>(glGetString(GL_RENDERER));
        const char *adreno = name ? strstr(name, "Adreno") : nullptr;
        if (!adreno) return MAX_SIZE;
        adreno += strcspn(adreno, "0123456789");
        const int number = atoi(adreno);
        return number > 0 && number <= 620 ? SMALL_SIZE : MAX_SIZE;
    }

    /* The app draws the start and the title's texts itself. */
    screens::Title title(NDS &nds) {
        screens::Title out;
        if (!gl) return out;
        auto &renderer = static_cast<GLRenderer &>(nds.GPU.GetRenderer());
        renderer.LogoReplaced = screens::has(screens::LOGO);
        renderer.TextReplaced = screens::has(screens::TOUCH);
        renderer.LogoElsewhere = screens::upper_shown();
        /* While the lower screen has the world and all the display. At a change this ends a picture early. */
        renderer.HideB = world(nds) == 1 && !screens::upper_shown() && screens::lower_alone();
        out.logo = renderer.HasLogo();
        out.own = renderer.GetLogo();
        out.age = int(nds.NumFrames - renderer.LogoSince());
        out.text = renderer.TextReplaced ? renderer.TitleText : 0;
        out.text_light = renderer.TitleAlpha / 16.f;
        /* The first screen: one layer on each of the two, faded by the "darker" effect. */
        const auto &a = nds.GPU.GPU2D_A, &b = nds.GPU.GPU2D_B;
        if (nds.NumFrames < 600 && (a.DispCnt & 0x1FFFF) == 0x10808 && (b.DispCnt & 0x1FFFF) == 0x10800)
            out.splash = (a.BlendCnt >> 6 & 3) == 3 ? 1 - std::min<int>(a.EVY, 16) / 16.f : 1;
        return out;
    }

    screens::Text text(NDS &nds) {
        screens::Text out;
        if (!gl || !screens::has_font()) return out;
        auto &renderer = static_cast<GLRenderer &>(nds.GPU.GetRenderer());
        renderer.FindLetters = letters::find;
        renderer.CirclesReplaced = true;
        std::copy_n(renderer.GetCircles(), 2, out.circles);
        if (screens::has_shapes()) {
            renderer.FindShapes = shapes::find;
            renderer.FindSpriteShape = shapes::find_sprite;
            renderer.IsClock = shapes::is_clock;
            renderer.Redraw = menus::find;
            renderer.Redrawn |= menus::news();
            renderer.RedrawnLost |= menus::lost();
            renderer.Corners = screens::corners();
            renderer.CornerColumns = screens::corner_columns();
            out.shapes = renderer.GetShapes();
        }
        for (const auto &l : renderer.GetLetters())
            out.letters.push_back({l.X, l.Y, l.Top, l.Bottom, l.Glyph, l.Lower, l.Shift, l.Layer, l.Order, 1, 0, 0, {l.Box[0], l.Box[1]}});
        out.colors = renderer.GetLetterColors();
        if (renderer.HideB) chat::show(nds, out);
        caution::show(nds, out);
        return out;
    }

    void apply(NDS &nds) {
        RendererSettings settings{size, !gl, true, true};
        nds.GPU.GetRenderer().SetRenderSettings(settings);
        SDL_Log("Drawn by %s at %dx, %d columns", gl ? "OpenGL ES" : "the processor", size,
                screens::WIDTH + nds.GPU.GPU3D.Margin * 2);
    }

    /* The world is there for the first time. */
    void begin(NDS &nds) {
        begun = true;
        if (size != first) resize(nds, first);
    }

    void resize(NDS &nds, int wanted) {
        size = wanted;
        apply(nds);
    }

    /* From now on, and at each start: it never changes while somebody plays. */
    void keep() {
        kept = size;
        const std::string text = std::to_string(kept);
        write(home + "/pixels-14.txt", text.data(), text.size());
    }

    screens::Pictures latest(NDS &nds) {
        void *upper = nullptr, *lower = nullptr;
        nds.GPU.GetFramebuffers(&upper, &lower);
        if (gl) {
            auto &renderer = static_cast<GLRenderer &>(nds.GPU.GetRenderer());
            /* How the game fades that screen in and out. */
            const int bright = nds.GPU.MasterBrightnessB, way = bright >> 14;
            const float much = std::min(bright & 31, 16) / 16.f;
            return {*static_cast<GLuint *>(upper), renderer.GetWorld(), renderer.GetSky(), renderer.ShowsOnlySky(),
                    way == 1 || way == 2 ? 1 - much : 1, way == 1 ? much : 0,
                    renderer.GetMoon().There, renderer.GetMoon().X, renderer.GetMoon().Y,
                    renderer.GetPlainSky(), renderer.GetMoon().Lights, renderer.SkyNumber, renderer.GetShade()};
        }
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        void *screens[] = {upper, lower};
        for (int i = 0; i < 2; i++)
            if (screens[i])
                (glTexSubImage3D)(GL_TEXTURE_2D_ARRAY, 0, 0, 0, i, screens::WIDTH, screens::HEIGHT, 1, GL_RGBA,
                                  GL_UNSIGNED_BYTE, screens[i]);
        return {texture};
    }
};

/* The screen that shows what the 3D engine draws, or -1. */
int world(NDS &nds) {
    u32 control = nds.GPU.GPU2D_A.DispCnt;
    bool drawn = (control >> 16 & 3) == 1 && control & 1 << 3 && control & 1 << 8;
    return !drawn ? -1 : nds.GPU.ScreenSwap ? 0 : 1;
}

/* Nothing to see on this screen: it is off or black. */
bool dark(NDS &nds, int screen) {
    bool first = (screen == 0) == nds.GPU.ScreenSwap;
    u32 control = first ? nds.GPU.GPU2D_A.DispCnt : nds.GPU.GPU2D_B.DispCnt;
    u16 brightness = first ? nds.GPU.MasterBrightnessA : nds.GPU.MasterBrightnessB;
    int mode = control >> 16 & (first ? 3 : 1);
    if (mode == 0 || (control & 1 << 7) || (brightness >> 14 == 2 && (brightness & 31) >= 16)) return true;
    const u8 *palette = &nds.GPU.Palette[first ? 0 : 0x400];
    if (mode > 1 || (control >> 8 & 15) || ((palette[0] | palette[1] << 8) & 0x7FFF)) return false;
    const u8 *sprites = &nds.GPU.OAM[first ? 0 : 0x400];
    for (int i = 0; control & 1 << 12 && i < 128; i++)
        if ((sprites[i * 8 + 1] & 3) != 2 && sprites[i * 8] < screens::HEIGHT && !sight::signal(nds, first, i)) return false;
    return true;
}

/* ---- Trial ---- */

/* Before the title it is black for some seconds. At the first start they are used to find the resolution: the game
 * runs ahead, unseen, until its world is there, draws that in each size, and goes back to the last black moment. */
struct Trial {
    static constexpr int AHEAD = 900, BETWEEN = 20; /* pictures */
    static constexpr double PATIENCE = 5; /* seconds */
    static constexpr int COUNT = 45; /* pictures for each size */
    static constexpr int SMALLEST = 2; /* fewer pixels look bad: only if the game itself turns out to be too slow */
    static constexpr double WORTH = 0.85; /* what a smaller size has to save */
    bool done = false;
    int waited = 0;

    /* Whether it was made, so that the next picture is another one than expected. */
    bool make(NDS &nds, Picture &picture, Haste &haste, SDL_Window *window, SDL_AudioDeviceID sound, int width, int height) {
        if (done || !picture.begun) return false;
        /* Too late: somebody would see it. */
        if (!picture.gl || waited++ > 120) return !(done = true);
        if (!is_black(nds)) return false;
        done = true;
        if (picture.kept) return false; /* It is known. */
        const auto begin = Clock::now();
        const std::vector<u8> old_save = save_data;
        const bool changed = save_changed, new_firmware = firmware_changed;
        nds.SetKeyMask(0xFFF);
        nds.ReleaseScreen();

        std::unique_ptr<Savestate> black;
        auto shown = begin;
        int pictures = 0;
        bool seen = false, found = false;
        for (int there = 0; pictures < AHEAD && !(found = is_there(nds, there)) && since(begin) < PATIENCE; pictures++) {
            seen |= !is_black(nds);
            if (pictures % BETWEEN == 0 && !seen) {
                auto state = std::make_unique<Savestate>();
                if (nds.DoSavestate(state.get()) && !state->Error) {
                    state->Finish();
                    black = std::move(state);
                }
            }
            step(nds);
            if (since(shown) > 2 * PICTURE) {
                shown = Clock::now();
                clear();
                screens::draw_loading(width, height);
                SDL_GL_SwapWindow(window);
            }
        }
        if (found) {
            screens::cover(true);
            /* The first ones prepare textures and programs. */
            for (int i = 0; i < 6; i++) show(nds, picture, haste, width, height);
            /* In the display's rhythm, as it will be played: the largest that keeps it. */
            auto keeps = [&](int size, double &time) {
                if (size != picture.size) picture.resize(nds, size);
                const Pace pace = play(nds, picture, haste, window, width, height);
                time = pace.whole;
                SDL_Log("Trial: %dx: every %.1f ms, %.1f ms of work, %d late", size, pace.whole * 1000, pace.work * 1000, pace.late);
                return pace.whole < 1.03 * PICTURE && pace.late <= COUNT / 20;
            };
            int best = picture.first;
            double before, time;
            if (!keeps(best, before))
                for (int size = best - 1; size >= SMALLEST; size--) {
                    const bool good = keeps(size, time);
                    /* Otherwise it is not the pixels that take the time. */
                    if (time > before * WORTH) break;
                    /* Perhaps the system was busy, as after an installation. */
                    if (keeps(size + 1, before)) break;
                    best = size;
                    before = time;
                    if (good) break;
                }
            if (picture.size != best) picture.resize(nds, best);
            picture.keep();
            screens::cover(false);
        }
        if (black) {
            Savestate back(black->Buffer(), black->Length(), false);
            if (!nds.DoSavestate(&back)) SDL_Log("Trial: cannot go back");
        }
        /* Nothing of it has happened. */
        save_data = old_save;
        save_changed = changed;
        firmware_changed = new_firmware;
        set_clock(nds);
        SDL_Log("Trial: %d pictures ahead, %s, %.1f s", pictures, found ? "the world" : "no world", since(begin));
        if (sound) SDL_ClearQueuedAudio(sound);
        return true;
    }

private:
    static bool is_black(NDS &nds) { return dark(nds, 0) && dark(nds, 1); }
    /* The town, not only its empty stage, which is there for a few pictures before it. */
    static bool is_there(NDS &nds, int &pictures) {
        const int screen = world(nds);
        const u32 polygons = nds.GPU.GPU3D.RenderNumPolygons;
        pictures = screen >= 0 && !dark(nds, screen) && polygons > 100 ? pictures + 1 : 0;
        return pictures > 0 && (polygons > 300 || pictures > 30);
    }

    static double since(Clock::time_point begin) { return std::chrono::duration<double>(Clock::now() - begin).count(); }

    static void step(NDS &nds) {
        static s16 unheard[4096];
        if (nds.GPU.GPU3D.Margin) sight::widen(nds);
        sight::mend(nds);
        tutorial::update(nds);
        looks::update(nds);
        sight::smooth(nds);
        sight::keep(nds);
        nds.RunFrame();
        while (nds.SPU.ReadOutput(unheard, 2048) > 0) {}
    }

    static void show(NDS &nds, Picture &picture, Haste &haste, int width, int height) {
        const auto begin = Clock::now();
        step(nds);
        screens::draw(picture.latest(nds), picture.size, nds.GPU.GPU3D.Margin, {world(nds), dark(nds, 0), dark(nds, 1)},
                      picture.title(nds), picture.text(nds), width, height);
        haste.took(since(begin));
    }

    struct Pace {
        double whole, work; /* seconds for a picture */
        int late;
    };

    static void clear() {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glDisable(GL_SCISSOR_TEST);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
    }

    /* What is drawn is covered with black before it is shown. */
    static Pace play(NDS &nds, Picture &picture, Haste &haste, SDL_Window *window, int width, int height) {
        Pace out = {};
        auto begin = Clock::now(), last = begin;
        for (int i = -5; i < COUNT; i++) {
            if (i == 0) begin = last = Clock::now();
            const auto start = Clock::now();
            show(nds, picture, haste, width, height);
            const double work = since(start);
            clear();
            screens::draw_loading(width, height);
            const double early = PICTURE - since(last);
            if (early > 0.002) SDL_Delay(Uint32(early * 1000) - 1);
            SDL_GL_SwapWindow(window);
            if (i >= 0) {
                out.work += work / COUNT;
                out.late += since(last) > 1.5 * PICTURE;
            }
            last = Clock::now();
        }
        out.whole = since(begin) / COUNT;
        return out;
    }
};

/* ---- Input ---- */

bool pressed(int button) { return buttons >> button & 1; }

void take_input(NDS &nds) {
    static bool layout_held;
    bool layout = pressed(SDL_CONTROLLER_BUTTON_RIGHTSTICK);
    if (layout && !layout_held) screens::next_layout();
    layout_held = layout;

    bool left = pressed(SDL_CONTROLLER_BUTTON_DPAD_LEFT), right = pressed(SDL_CONTROLLER_BUTTON_DPAD_RIGHT);
    bool up = pressed(SDL_CONTROLLER_BUTTON_DPAD_UP), down = pressed(SDL_CONTROLLER_BUTTON_DPAD_DOWN);
    float x = axes[SDL_CONTROLLER_AXIS_LEFTX] / 32767.f, y = axes[SDL_CONTROLLER_AXIS_LEFTY] / 32767.f;
    if (x * x + y * y > 0.35f * 0.35f) {
        /* Eight directions, each as wide as the others. */
        int direction = int(roundf(atan2f(y, x) / float(M_PI) * 4)) & 7;
        right |= direction == 7 || direction <= 1;
        down |= direction >= 1 && direction <= 3;
        left |= direction >= 3 && direction <= 5;
        up |= direction >= 5;
    }
    bool held[] = {pressed(SDL_CONTROLLER_BUTTON_A), pressed(SDL_CONTROLLER_BUTTON_B),
                   pressed(SDL_CONTROLLER_BUTTON_BACK), pressed(SDL_CONTROLLER_BUTTON_START),
                   right, left, up, down,
                   pressed(SDL_CONTROLLER_BUTTON_RIGHTSHOULDER), pressed(SDL_CONTROLLER_BUTTON_LEFTSHOULDER),
                   pressed(SDL_CONTROLLER_BUTTON_X), pressed(SDL_CONTROLLER_BUTTON_Y)};
    u32 keys = 0xFFF; /* a bit is 0 while the key is held */
    for (int i = 0; i < 12; i++)
        if (held[i]) keys &= ~(1u << i);
    /* The game asks that when Start is pressed. */
    static int saving;
    constexpr int START = 3, SAVING_FRAMES = 6;
    if (screens::save_pressed()) {
        sight::press(nds);
        saving = SAVING_FRAMES;
    }
    if (saving > 0 && saving--) keys &= ~(1u << START);
    nds.SetKeyMask(keys);

    const bool menu = sight::menu(nds);
    screens::show_menu(menu, menu && sight::designs(nds));
    screens::Point at;
    if (screens::touching(at)) nds.TouchScreen(at.x, at.y);
    else nds.ReleaseScreen();
    if (screens::pattern_held()) sight::dots(nds);
}

/* ---- Sound ---- */

/* How much sound waits to be played, in seconds. Much at the start, so that the music goes on whatever is loaded; where
 * nothing needs it, it gets less, as the sound comes later by that. */
struct Reserve {
    static constexpr double MOST = 0.17, LEAST = 0.08, AHEAD = 0.45; /* AHEAD: for the first picture of the town */
    double wanted = MOST, least = 1;
    int count = 0;

    void had(double waiting) {
        least = std::min(least, waiting);
        if (waiting < SOUND_SAFE) {
            wanted = std::min(MOST, wanted * 1.3);
            count = 0;
            least = 1;
        } else if (++count >= 600) {
            if (least > wanted * 0.6) wanted = std::max(LEAST, wanted * 0.8);
            count = 0;
            least = 1;
        }
    }

    /* Then it is worth leaving out a picture. */
    double low() const { return std::min(wanted * 0.8, 0.07); }
} reserve;

void play_sound(NDS &nds, SDL_AudioDeviceID sound) {
    static s16 samples[4096];
    int count;
    while ((count = nds.SPU.ReadOutput(samples, 2048)) > 0)
        if (sound) SDL_QueueAudio(sound, samples, count * 4);
    if (!sound) return;
    int waiting = SDL_GetQueuedAudioSize(sound) / 4;
    if (waiting > SOUND_RATE * 0.6) SDL_ClearQueuedAudio(sound); /* the game stood still */
    /* Less than one percent faster or slower at most, so that the sound neither runs dry nor lags. */
    static double skew = 1;
    double wanted = 1 + std::clamp((double(waiting) / SOUND_RATE - reserve.wanted) / reserve.wanted, -1.0, 1.0) * 0.0075;
    skew += (wanted - skew) * 0.05;
    nds.SPU.SetOutputSkew(skew);
}

void write_saves(NDS &nds) {
    if (save_changed) {
        save_changed = false;
        write(save_path, save_data.data(), save_data.size());
    }
    if (firmware_changed) {
        firmware_changed = false;
        const Firmware &firmware = nds.SPI.GetFirmware();
        write(saves + "/ds-settings.bin", firmware.Buffer(), firmware.Length());
    }
}

double seconds(Clock::duration time) { return std::chrono::duration<double>(time).count(); }
}

void game_saved(const u8 *data, u32 size) {
    save_data.assign(data, data + size);
    save_changed = true;
}

void game_firmware_saved() { firmware_changed = true; }

void port_pads(uint32_t held[PADS], int16_t moved[PADS][PAD_AXES]) {
    buttons = held[0];
    memcpy(axes, moved[0], sizeof(axes));
}

/* When pictures are really seen, as the display tells a few pictures later: so it is known how long the next one may take. */
struct Seen {
    static constexpr int KEPT = 32;
    static constexpr double RATE = 60;
    struct One { EGLuint64KHR id; double at, room; bool known, asked; };
    One ones[KEPT] = {};
    u64 count = 0;
    PFNEGLGETNEXTFRAMEIDANDROIDPROC next = nullptr;
    PFNEGLGETFRAMETIMESTAMPSANDROIDPROC times = nullptr;
    EGLSurface surface = EGL_NO_SURFACE;
    bool works = false;
    double needs = 0.022; /* from the drawing to the display, at least: less is late nearly always */
    double gap = 1 / RATE; /* of the display */
    int stood = 0; /* pictures that were seen for longer than they should, for the log */

    One &of(u64 number) { return ones[number % KEPT]; }

    void start() {
        next = reinterpret_cast<PFNEGLGETNEXTFRAMEIDANDROIDPROC>(SDL_GL_GetProcAddress("eglGetNextFrameIdANDROID"));
        times = reinterpret_cast<PFNEGLGETFRAMETIMESTAMPSANDROIDPROC>(SDL_GL_GetProcAddress("eglGetFrameTimestampsANDROID"));
    }

    static double now() {
        timespec time {};
        clock_gettime(CLOCK_MONOTONIC, &time);
        return time.tv_sec + time.tv_nsec * 1e-9;
    }

    void ask() {
        const EGLDisplay display = eglGetCurrentDisplay();
        const EGLSurface current = eglGetCurrentSurface(EGL_DRAW);
        if (current != surface) {
            surface = current;
            count = 0;
            works = next && times && surface != EGL_NO_SURFACE && eglSurfaceAttrib(display, surface, EGL_TIMESTAMPS_ANDROID, EGL_TRUE);
            if (!works) SDL_Log("The display does not tell when pictures are seen");
        }
        if (!works) return;
        for (u64 i = count > KEPT - 2 ? count - (KEPT - 2) : 0; i < count; i++) {
            One &one = of(i);
            if (one.known || !one.asked) continue;
            const EGLint what = EGL_DISPLAY_PRESENT_TIME_ANDROID;
            EGLnsecsANDROID time = 0;
            const bool told = times(display, surface, one.id, 1, &what, &time);
            if (told && time == EGL_TIMESTAMP_PENDING_ANDROID) break;
            if (!told || time <= 0) {
                one.asked = false;
                continue;
            }
            one.at = time * 1e-9;
            one.known = true;
            if (i == 0 || !of(i - 1).known) continue;
            const double step = one.at - of(i - 1).at;
            /* Learned from those that were nearly late or nearly not. */
            const bool late = step > gap * 1.5;
            if (late != one.room < needs && std::abs(one.room - needs) < 0.008)
                needs = std::clamp(needs + (late ? 0.0005 : -0.0005), 0.012, 0.030);
            if (step > 0.004 && step < gap * 1.1) gap += (step - gap) * 0.05;
            stood += step > 1.5 / RATE && step < 0.25;
        }
    }

    /* The time until the next picture is due, or less than nothing if nobody knows. The last one that is known sets the
     * rhythm, those after it come one after another. */
    double room() {
        ask();
        if (!works || !count) return -1;
        u64 known = count - 1;
        const u64 oldest = count > KEPT - 2 ? count - (KEPT - 2) : 0;
        while (known > oldest && !of(known).known) known--;
        const double each = std::max(1.0, std::round(1 / RATE / gap)) * gap;
        double at = of(known).at;
        for (u64 i = known + 1; i < count; i++) at = std::max(of(i).at, at + each);
        return at + each - now();
    }

    /* Before a picture is drawn. */
    void draws() {
        const double left = room();
        if (!works) return;
        One &one = of(count);
        one = {};
        one.room = left;
        one.at = now() + std::max(left, needs);
    }

    /* Right before it goes to the display. */
    void goes() {
        if (!works) return;
        One &one = of(count++);
        one.asked = next(eglGetCurrentDisplay(), surface, &one.id);
    }
} seen;

/* The game makes its world for every second or third picture only, which then takes much longer than the others. */
struct Rhythm {
    static constexpr int KEPT = 9;
    double times[KEPT] = {}; /* the latest one first */

    void add(double time) {
        std::copy_backward(times, times + KEPT - 1, times + KEPT);
        times[0] = time;
    }

    double last() const { return times[0]; }

    /* What the next one may take, if it goes on like this. */
    double next() const {
        double best = 1e9, out = times[0];
        for (int every = 1; every <= 3; every++) {
            double off = 0;
            for (int i = 0; i + every < KEPT && i < 6; i++) off += std::abs(times[i] - times[i + every]);
            if (off < best) {
                best = off;
                out = times[every - 1];
            }
        }
        return out;
    }
};

int port_main(void) {
    home = getenv("HOME") ? getenv("HOME") : ".";
    saves = getenv("WILDWORLD_SAVES") ? getenv("WILDWORLD_SAVES") : home;
    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO) != 0) SDL_Log("SDL: %s", SDL_GetError());
    SDL_Window *window = SDL_CreateWindow("Wild World", 0, 0, 1280, 720, SDL_WINDOW_OPENGL);
    if (!window || !SDL_GL_CreateContext(window)) {
        SDL_Log("Window: %s", SDL_GetError());
        return 1;
    }
    std::unique_ptr<NDS> nds = make_console();
    if (!nds) return 2;
    if (!screens::start(home.c_str())) return 3;
    if (const char *pictures = getenv("WILDWORLD_PICTURES")) menus::start(pictures);
    Picture picture;
    int lines = 0;
    SDL_GL_GetDrawableSize(window, nullptr, &lines);
    picture.start(*nds, lines);
    Trial trial;
    nds->Reset();
    picture.apply(*nds);
    set_clock(*nds);
    nds->SetupDirectBoot("game.nds");
    nds->Start();

    SDL_AudioSpec spec;
    SDL_zero(spec);
    spec.freq = SOUND_RATE;
    spec.format = AUDIO_S16SYS;
    spec.channels = 2;
    spec.samples = 512;
    SDL_AudioDeviceID sound = SDL_OpenAudioDevice(nullptr, 0, &spec, nullptr, 0);
    if (sound) SDL_PauseAudioDevice(sound, 0);
    else SDL_Log("Sound: %s", SDL_GetError());

    auto due = Clock::now(), last = due, measured = due;
    double busy = 0;
    Rhythm rhythm;
    Haste haste;
    haste.start();
    int width = 0, height = 0;
    int pictures = 0, skipped = 0, since_hidden = 0;
    seen.start();
    for (bool running = true; running;) {
        for (SDL_Event event; SDL_PollEvent(&event);)
            if (event.type == SDL_QUIT) running = false;
        auto now = Clock::now();
        if (seconds(now - last) > 1) {
            /* Back from the game menu: the time went on. */
            set_clock(*nds);
            due = measured = now;
            busy = pictures = skipped = 0;
        }
        last = now;

        set_battery(*nds);
        take_input(*nds);
        SDL_GL_GetDrawableSize(window, &width, &height);
        int margin = picture.gl && width > 0 && height > 0 ? screens::margin(width, height) : 0;
        if (margin != nds->GPU.GPU3D.Margin) {
            nds->GPU.GPU3D.Margin = margin;
            picture.apply(*nds);
        }
        if (margin) sight::widen(*nds);
        sight::mend(*nds);
        tutorial::update(*nds);
        looks::update(*nds);
        visit::update(*nds);
        sight::smooth(*nds);
        sight::keep(*nds);
        auto run = [&] {
            const auto start = Clock::now();
            nds->RunFrame();
            rhythm.add(seconds(Clock::now() - start));
            play_sound(*nds, sound);
        };
        /* What the game is behind is missing from the sound that waits. Then it goes on without a picture, but only by one at
         * a time, so that the world does not jump, and best while the display has enough pictures to show meanwhile. Only if
         * the sound is about to end several are left out at once: it has to go on in any case. It is known before whether a
         * picture will be seen, so that nothing is drawn for the others, and the world, which is made for the picture after,
         * only once it is needed. */
        auto waiting = [&] { return double(SDL_GetQueuedAudioSize(sound) / 4) / SOUND_RATE; };
        auto draws = [&](bool picture_seen, bool next_seen) {
            if (!picture.gl) return;
            auto &renderer = static_cast<GLRenderer &>(nds->GPU.GetRenderer());
            renderer.Hidden = !picture_seen;
            renderer.WorldWanted = next_seen;
        };
        const auto picture_time = std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double>(PICTURE));
        if (port_unseen && port_unseen() && picture.begun) {
            /* Behind EmuGo!'s menu, because others play along. */
            draws(false, false);
            run();
            write_saves(*nds);
            due = std::max(due + picture_time, Clock::now() - 4 * picture_time);
            std::this_thread::sleep_until(due);
            SDL_GL_SwapWindow(window);
            measured = Clock::now();
            busy = pictures = skipped = 0;
            continue;
        }
        const double left = waiting() + PICTURE - rhythm.next();
        if (sound) reserve.had(left);
        since_hidden++;
        if (sound && picture.begun && left < reserve.low()) {
            const double room = seen.room();
            const bool fits = room < 0 ? rhythm.next() + rhythm.last() < 1.35 * PICTURE : room > seen.needs + rhythm.next() + rhythm.last();
            if (left < SOUND_ENDS || (since_hidden > 1 && (left < SOUND_LOW || (fits && since_hidden > 2))))
                for (int i = 1; i <= MOST_HIDDEN; i++) {
                    const bool last = i == MOST_HIDDEN || waiting() + 2 * (PICTURE - rhythm.next()) >= SOUND_LOW;
                    draws(false, last);
                    run();
                    skipped++;
                    since_hidden = 0;
                    if (last) break;
                    take_input(*nds);
                }
        }
        draws(true, true);
        run();
        /* In the black before the title some sound is made in advance: the town's first pictures take a third of a second. */
        if (sound && picture.begun && nds->NumFrames < 3000 && nds->GPU.GPU3D.RenderNumPolygons == 0 &&
            waiting() < Reserve::AHEAD) run();
        due = std::max(due, Clock::now() - 2 * picture_time);
        write_saves(*nds);
        clipboard::update(*nds, {screens::fetch_clipboard, screens::put_clipboard});

        if (!picture.begun && world(*nds) >= 0) {
            picture.begin(*nds);
            continue;
        }
        if (trial.make(*nds, picture, haste, window, sound, width, height)) {
            due = measured = last = Clock::now();
            busy = pictures = skipped = 0;
            rhythm = {};
            continue;
        }
        if (picture.gl) seen.draws();
        screens::draw(picture.latest(*nds), picture.size, nds->GPU.GPU3D.Margin, {world(*nds), dark(*nds, 0), dark(*nds, 1), sight::black(*nds, 1)},
                      picture.title(*nds), picture.text(*nds), width, height);
        const double took = seconds(Clock::now() - now);
        busy += took;
        haste.took(took);
        pictures++;

        /* Displays with 120 Hz show each picture twice. */
        due += std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double>(PICTURE));
        double early = seconds(due - Clock::now());
        if (early < 0)
            due += std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double>(std::min(-early, SLACK)));
        if (early > 0.002) SDL_Delay(Uint32(early * 1000) - 1);
        else if (early < -4 * PICTURE) due = Clock::now();
        if (picture.gl) seen.goes();
        SDL_GL_SwapWindow(window);

        double time = seconds(Clock::now() - measured);
        if (time > 1.5) {
#ifdef COUNT_CALLS
            /* The counts for handheld.profdata, see CMakeLists.txt */
            static int written = 0;
            if (++written % 10 == 0) {
                const std::string place = saves + "/calls.profraw";
                __llvm_profile_set_filename(place.c_str());
                SDL_Log("Calls: %d, %s", __llvm_profile_write_file(), place.c_str());
            }
#endif
            SDL_Log("%.1f pictures/s, %d skipped, %d stood, %.1f ms each, sound %d ms", pictures / time, skipped, seen.stood,
                    busy * 1000 / pictures,
                    sound ? int(SDL_GetQueuedAudioSize(sound) / 4 * 1000 / SOUND_RATE) : 0);
            seen.stood = 0;
            measured = Clock::now();
            busy = pictures = skipped = 0;
        }
    }
    write_saves(*nds);
    if (sound) SDL_CloseAudioDevice(sound);
    return 0;
}
