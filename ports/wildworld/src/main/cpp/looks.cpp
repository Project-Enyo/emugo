#include "looks.h"

#include <string.h>

#include <algorithm>
#include <array>
#include <string>

#include "NDS.h"
#include "letters.h"
#include "rom.h"
#include "talk.h"

using namespace melonDS;

namespace looks {
namespace {
enum Topic : int { SKIN, HAIR, EYES, EYE_COLOR, TOPICS };
constexpr int CHOICES = 8, ON_PAGE = 4; /* and one for the other page */

/* In the European game's languages, in its own (Western) characters. */
struct Words {
    const char *folder, *questions[TOPICS], *again; /* and what he asks on the other page */
    const char *skins[ON_PAGE + 1], *hairs[CHOICES], *eyes[CHOICES], *eye_colors[CHOICES], *others;
};
const Words WORDS[] = {
    {"ENG", {"One more thing...\nWhat color is\nyer skin?", "And yer hair?",
        "What do\nyer eyes\nlook like?", "And what color\nare they?"}, "Which one,\nthen?",
        {"Very light!", "Light!", "Tan!", "Dark!", "Very dark!"},
        {"Dark brown!", "Brown!", "Blond!", "Red!", "Blue!", "Green!", "Pink!", "White!"},
        {"Big ones!", "Small ones!", "Plain ones!", "With lashes!", "Sleepy ones!", "Bold ones!", "Sly ones!", "With rosy cheeks!"},
        {"Brown!", "Black!", "Blue!", "Green!", "Gray!", "Light blue!", "Amber!", "Violet!"}, "Something else..."},
    {"FRN", {"Au fait...\nDe quelle couleur\nest ta peau?", "Et tes cheveux?",
        "Comment sont\ntes yeux?", "Et de quelle\ncouleur?"}, "Alors,\nlaquelle?",
        {"Tr\350s claire!", "Claire!", "H\342l\351""e!", "Fonc\351""e!", "Tr\350s fonc\351""e!"},
        {"Brun fonc\351!", "Bruns!", "Blonds!", "Roux!", "Bleus!", "Verts!", "Roses!", "Blancs!"},
        {"Grands!", "Petits!", "Simples!", "Avec des cils!", "Endormis!", "S\351rieux!", "Malicieux!", "Et joues roses!"},
        {"Marron!", "Noirs!", "Bleus!", "Verts!", "Gris!", "Bleu clair!", "Ambre!", "Violets!"}, "Autre chose..."},
    {"GER", {"Harrr, noch was...\nWelche Hautfarbe\nhast du?", "Und welche\nHaarfarbe?",
        "Wie sehen\ndeine Augen\naus?", "Und welche\nAugenfarbe?"}, "Welche denn?",
        {"Ganz hell!", "Hell!", "Gebr\344unt!", "Dunkel!", "Ganz dunkel!"},
        {"Dunkelbraun!", "Braun!", "Blond!", "Rot!", "Blau!", "Gr\374n!", "Rosa!", "Wei\337!"},
        {"Gro\337""e!", "Kleine!", "Einfache!", "Mit Wimpern!", "M\374""de!", "Ernste!", "Verschmitzte!", "Und rote Wangen!"},
        {"Braun!", "Schwarz!", "Blau!", "Gr\374n!", "Grau!", "Hellblau!", "Bernstein!", "Violett!"}, "Anders..."},
    {"ITA", {"Ancora una cosa...\nDi che colore hai\nla pelle?", "E i capelli?",
        "Come sono\ni tuoi occhi?", "E di che colore\nsono?"}, "Allora,\nquale?",
        {"Molto chiara!", "Chiara!", "Abbronzata!", "Scura!", "Molto scura!"},
        {"Castano scuro!", "Castani!", "Biondi!", "Rossi!", "Blu!", "Verdi!", "Rosa!", "Bianchi!"},
        {"Grandi!", "Piccoli!", "Semplici!", "Con le ciglia!", "Assonnati!", "Seri!", "Furbi!", "E guance rosse!"},
        {"Marroni!", "Neri!", "Blu!", "Verdi!", "Grigi!", "Azzurri!", "Ambra!", "Viola!"}, "Altro..."},
    {"SPN", {"Una cosa m\341s...\n\277De qu\351 color\ntienes la piel?", "\277Y el pelo?",
        "\277""C\363mo son\ntus ojos?", "\277Y de qu\351 color\nson?"}, "\277""Cu\341l,\nentonces?",
        {"\241Muy clara!", "\241""Clara!", "\241Morena!", "\241Oscura!", "\241Muy oscura!"},
        {"\241""Casta\361o oscuro!", "\241""Casta\361o!", "\241Rubio!", "\241Rojo!", "\241""Azul!", "\241Verde!", "\241Rosa!", "\241""Blanco!"},
        {"\241Grandes!", "\241Peque\361os!", "\241Sencillos!", "\241""Con pesta\361""as!", "\241So\361olientos!", "\241Serios!", "\241P\355""caros!", "\241Y mofletes rojos!"},
        {"\241Marrones!", "\241Negros!", "\241""Azules!", "\241Verdes!", "\241Grises!", "\241""Celestes!", "\241\301mbar!", "\241Violetas!"}, "Otra cosa..."},
};
/* What these choices are in the game: how brown the skin is, the hair's color, and the faces of boys and of girls. */
constexpr u8 SKIN_OF[] = {0, 1, 3, 5, 7}, HAIR_OF[] = {0, 1, 4, 2, 3, 5, 6, 7};
constexpr u8 FACE_OF[2][CHOICES] = {{7, 3, 4, 0, 2, 1, 5, 6}, {8, 15, 14, 12, 11, 9, 13, 10}};
constexpr u8 CUT_OF[2] = {1, 8}; /* the hair, until the player goes to the hairdresser */

/* In sequence3_.bmg: once he knows whether the player is a girl or a boy, he asks where to go, in other words if he was
 * wrong at first. His new questions come before that. */
/* In sequence1_.bmg, before the title screen's menu, and in sequence2_.bmg, when the game ends. How wide the menus are. */
const std::vector<int> GREETINGS = {45, 46, 47, 49}, QUITS = {0};
constexpr int TITLE_MENU = 92, QUIT_MENU = 92;
constexpr int COUNT = 51, WHERE_TO[] = {15, 16};
using namespace std::string_literals;
const std::string PLAIN = "\x1A\x05\x07\x00\x00"s, CHOICE = "\x1A\x0A\x02\x03\x00"s; /* and which text comes after each of 5 */
/* The number of the text that is shown tells what was chosen: each choice has one of its own, even if they say the same. */
struct Answer {
    int topic = -1, choice = -1;
};
std::vector<Answer> answers; /* from the text COUNT on */

/* Where the European game keeps things, as in tutorial.cpp: the talk with its file's name and the text's number, who
 * plays, and the players with their looks. */
constexpr u32 RAM = 0x02000000, RAM_SIZE = 0x400000, TALK = 0x021CD520, TALK_TEXT = 0x528, TALK_FILE = 0xA21, WHO = 0x021D3F14,
              PLAYERS = 0x021DAA04, PLAYER_SIZE = 0x228C, FACE = 0x223C, COLOR = 0x223D, GENDER = 0x228A, OWN = 0x228B;
/* FACE has the hair's cut in its upper half and the face in its lower one, first the boys' 8. COLOR has how brown the sun
 * has made the skin, and the hair's color. OWN is never used, but is copied and saved with the rest: this bit, the
 * eyes' color and the skin. */
constexpr u8 MARK = 0x80;
/* What comes after each text of the driver's: 32 times its number, a function and 0. The two entries of WHERE_TO have the
 * same function, which lets the player write the town's name. A text without an entry leads where its choice says. */
constexpr u32 AFTER = 0x0225DAE8, AFTER_SIZE = 12, FIRST_ASKING = 5, ASK_NAME = 0x0225CEE1;

/* The colors for each face, and for each hair color, with each skin. */
constexpr int SKINS = 8, FACES = 16, HAIRS = 8, HAIR_FILES = FACES * SKINS, FILES = HAIR_FILES + HAIRS * SKINS;
constexpr u32 COLORS_AT = 196;
constexpr int FACE_COLORS = 16, HAIR_COLORS = 8;
/* The eyes' colors, which are a face's first two, in the order of the words above: dark and light, with 5 bits for each
 * of R, G and B from the lowest on. */
constexpr u16 rgb(int r, int g, int b) { return u16(r >> 3 | g >> 3 << 5 | b >> 3 << 10); }
constexpr u16 EYE_COLORS[CHOICES][2] = {
    {rgb(180, 90, 57), rgb(213, 156, 123)}, {rgb(0, 0, 0), rgb(82, 82, 82)}, {rgb(57, 90, 180), rgb(131, 164, 230)},
    {rgb(66, 130, 90), rgb(123, 184, 139)}, {rgb(98, 123, 139), rgb(164, 180, 189)}, {rgb(48, 156, 214), rgb(148, 214, 246)},
    {rgb(200, 132, 32), rgb(236, 196, 116)}, {rgb(124, 78, 172), rgb(184, 154, 220)}};

/* From the ROM. */
bool asks;
struct Colors {
    u32 at; /* in the ROM */
    std::array<u8, FACE_COLORS * 2> own;
    int size;
};
std::vector<Colors> files;

std::array<int, TOPICS> chosen;
bool pending; /* the game has yet to take the answers */

/* All of his questions, before he goes on with what he says in the text n. */
void with_questions(talk::File &file, const Words &words, int n) {
    /* A question's two pages, whose choices lead to the texts from first on. */
    auto page = [&](const char *question, const char *const *choices, bool all, int first) {
        std::string out = PLAIN + question;
        out += CHOICE;
        for (int i = 0; i <= ON_PAGE; i++) out += char(first + i);
        for (int i = 0; i < ON_PAGE; i++) out += "\n"s + choices[i];
        return out + "\n" + (all ? choices[ON_PAGE] : words.others);
    };
    const std::string goes_on = file.text(n);
    const char *const *choices[] = {words.skins, words.hairs, words.eyes, words.eye_colors};
    /* The texts that come after a choice are the next question, or the other page. The first is his own text. */
    int next = file.count();
    std::string text = page(words.questions[SKIN], words.skins, true, next);
    file.change(n, text);
    auto add = [&](const std::string &words_now, int count, Topic topic, int from) {
        for (int i = 0; i < count; i++) {
            file.add(words_now, n); /* each time anew, as the game takes the next one's place for its end */
            answers.push_back({topic, from < 0 ? -1 : from + i});
        }
    };
    for (int topic = SKIN; topic < TOPICS; topic++) {
        const bool last = topic == TOPICS - 1;
        const int count = topic == SKIN ? ON_PAGE + 1 : ON_PAGE;
        if (topic == SKIN) {
            next += count;
            add(page(words.questions[HAIR], words.hairs, false, next), count, SKIN, 0);
            continue;
        }
        /* The first page's choices, its way to the second page, that one's choices, and the way back. */
        const int first = next, second = first + ON_PAGE + 1, after = second + ON_PAGE + 1;
        const std::string follows = last ? goes_on : page(words.questions[topic + 1], choices[topic + 1], false, after);
        add(follows, ON_PAGE, Topic(topic), 0);
        add(page(words.again, choices[topic] + ON_PAGE, false, second), 1, Topic(topic), -1);
        add(follows, ON_PAGE, Topic(topic), ON_PAGE);
        add(page(words.questions[topic], choices[topic], false, first), 1, Topic(topic), -1);
        next = after;
    }
}

u8 &byte(NDS &nds, u32 at) { return nds.MainRAM[at - RAM]; }

/* The game reads a player's colors from the ROM each time it needs them. There they get those that were chosen. */
void paint(NDS &nds, u32 who) {
    static std::vector<int> changed;
    static u32 last = ~0u;
    const u8 face = byte(nds, who + FACE) & 15, hair = byte(nds, who + COLOR) & 7, own = byte(nds, who + OWN);
    const u32 now = own & MARK ? u32(own) << 16 | face << 8 | hair : 0;
    if (now == last) return;
    last = now;
    auto *cart = nds.NDSCartSlot.GetCart();
    if (!cart || !cart->GetROM()) return;
    /* It is this port's own copy, in memory. */
    u8 *rom = const_cast<u8 *>(cart->GetROM());
    auto put = [&](int file, const u8 *colors) {
        if (files[file].at + files[file].size <= cart->GetROMLength()) memcpy(rom + files[file].at, colors, files[file].size);
    };
    for (int file : changed) put(file, files[file].own.data());
    changed.clear();
    if (!now) return;
    const int skin = own & 7;
    const u16 *eyes = EYE_COLORS[own >> 4 & 7];
    for (int sun = 0; sun < SKINS; sun++) {
        const int brown = std::min(skin + sun, SKINS - 1);
        auto colors = files[face * SKINS + brown].own;
        for (int i = 0; i < 2; i++) {
            colors[i * 2] = u8(eyes[i]);
            colors[i * 2 + 1] = u8(eyes[i] >> 8);
        }
        const int file = face * SKINS + sun, hairs = HAIR_FILES + hair * SKINS;
        put(file, colors.data());
        put(hairs + sun, files[hairs + brown].own.data());
        changed.insert(changed.end(), {file, hairs + sun});
    }
}
}

void offer(std::vector<uint8_t> &rom) {
    asks = false;
    if (rom.size() < 0x200 || memcmp(&rom[12], "ADMP", 4) != 0) return;
    files.clear();
    for (int i = 0; i < FILES; i++) {
        const uint32_t entry = rom::entry(rom, "PPal/" + std::to_string(i / 32) + "/" + std::to_string(i) + ".nsbtx");
        const uint32_t from = entry ? rom::number(rom, entry, 4) : 0, to = entry ? rom::number(rom, entry + 4, 4) : 0;
        const int size = (i < HAIR_FILES ? FACE_COLORS : HAIR_COLORS) * 2;
        if (!from || from + COLORS_AT + size > to || to > rom.size() || memcmp(&rom[from], "BTX0", 4) != 0) return;
        Colors one{from + COLORS_AT, {}, size};
        std::copy_n(rom.begin() + one.at, size, one.own.begin());
        files.push_back(one);
    }
    std::array<int, 256> widths{};
    for (const letters::Glyph &glyph : letters::font())
        if (glyph.style == letters::TEXT && glyph.code < widths.size()) widths[glyph.code] = glyph.width + 1;
    for (const Words &words : WORDS) {
        const std::string folder = "script/"s + words.folder + "/message/sp/etc/", path = folder + "sequence3_.bmg";
        /* The resident on the title screen. */
        talk::File title;
        if (title.read(rom::file(rom, folder + "sequence1_.bmg"))) {
            /* In German no other ends of lines are enough. */
            for (int n : GREETINGS) {
                std::string text = title.text(n);
                const char *const own = ",\nnicht wahr?";
                if (const size_t at = text.find(own); at != text.npos) title.change(n, text.replace(at, strlen(own), ", oder?"));
            }
            title.uncover(widths, GREETINGS, 5, TITLE_MENU);
            rom::replace(rom, folder + "sequence1_.bmg", title.write());
        }
        talk::File quit;
        if (quit.read(rom::file(rom, folder + "sequence2_.bmg"))) {
            quit.uncover(widths, QUITS, 2, QUIT_MENU);
            rom::replace(rom, folder + "sequence2_.bmg", quit.write());
        }
        talk::File file;
        if (!file.read(rom::file(rom, path)) || file.count() != COUNT) continue;
        answers.clear();
        file.uncover(widths);
        for (int n : WHERE_TO) with_questions(file, words, n);
        asks |= rom::replace(rom, path, file.write());
    }
}

void update(NDS &nds) {
    if (!asks) return;
    auto word = [&](u32 at) {
        u32 out = 0;
        if (at - RAM < RAM_SIZE - 4) memcpy(&out, &byte(nds, at), 4);
        return out;
    };
    const u32 talk = word(TALK), player = byte(nds, WHO);
    if (player > 3) return;
    const u32 who = PLAYERS + player * PLAYER_SIZE;
    const bool talks = talk >= RAM && talk - RAM < RAM_SIZE - 0x1000;
    const char *file = talks ? reinterpret_cast<const char *>(&byte(nds, talk + TALK_FILE)) : "";
    if (talks && !memcmp(file + 11, "/message/sp/etc/sequence3_.bmg", 30)) {
        const u32 text = word(talk + TALK_TEXT) - COUNT;
        if (text < answers.size() && answers[text].choice >= 0) {
            chosen[answers[text].topic] = answers[text].choice;
            pending = answers[text].topic == TOPICS - 1;
        }
        /* Only after the last answer comes what the game has after his own text. */
        for (int i = 0; i < 2; i++) {
            const u32 entry = AFTER + (FIRST_ASKING + i) * AFTER_SIZE;
            if (word(entry + 4) != ASK_NAME) continue;
            const u32 number = pending ? word(talk + TALK_TEXT) : 0x100 | WHERE_TO[i]; /* that no text has */
            memcpy(&byte(nds, entry), &number, 4);
        }
    } else if (talks && file[11]) pending = false;
    /* The game makes up the face and the hair from his other questions, at the end of the ride. They change nothing here. */
    if (pending) {
        const bool girl = byte(nds, who + GENDER) & 1;
        u8 &color = byte(nds, who + COLOR);
        byte(nds, who + FACE) = u8(CUT_OF[girl] << 4 | FACE_OF[girl][chosen[EYES]]);
        color = u8((color & 0xF8) | HAIR_OF[chosen[HAIR]]);
        byte(nds, who + OWN) = u8(MARK | chosen[EYE_COLOR] << 4 | SKIN_OF[chosen[SKIN]]);
    }
    paint(nds, who);
}
}
