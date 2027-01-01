#include "tutorial.h"

#include <string.h>

#include <algorithm>
#include <string>

#include "NDS.h"
#include "rom.h"
#include "talk.h"

using namespace melonDS;

namespace tutorial {
namespace {
/* The European game's languages, in its own (Western) characters. */
struct Words {
    const char *folder, *question, *yes, *no, *pity, *bye;
};
const Words WORDS[] = {
    {"ENG", "Or do you know\nyour way around already and\ndon't need the job, hm?",
        "I'll be there!", "I don't need it!",
        "Oh, really? What a pity!\nThen come by the shop\nto buy something, hm?\n", "Well then, good-bye!"},
    {"FRN", "Ou bien tu sais\nd\351j\340 tout et tu n'as pas\nbesoin de ce travail, hm?",
        "J'arrive!", "Pas besoin!",
        "Ah bon? Quel dommage!\nAlors passe au magasin\npour tes achats, hm?\n", "Eh bien, \340 bient\364t!"},
    {"GER", "Oder kennst\ndu dich schon aus und\nbrauchst den Job nicht, hm?",
        "Ich komme!", "Brauch ich nicht!",
        "Ach, wirklich? Wie schade!\nDann komm eben zum\nEinkaufen vorbei, hm?\n", "Also dann,\nauf Wiedersehen!"},
    {"ITA", "O forse sai gi\340\ntutto e non ti serve\nquesto lavoro, eh?",
        "Arrivo!", "Non mi serve!",
        "Davvero? Che peccato!\nAllora passa dal negozio\nper i tuoi acquisti, eh?\n", "Beh, a presto!"},
    {"SPN", "\277O ya te lo\nsabes todo y no\nnecesitas el trabajo?",
        "\241All\355 estar\351!", "\241No me hace falta!",
        "\277De verdad? \241Qu\351 pena!\nEntonces p\341sate por la\ntienda a comprar algo, \277s\355?\n", "Bien, \241hasta pronto!"},
};
/* The question's first line is short, as the choices cover what is right of it. In sequence4_.bmg: what he says to a town's first player, and to one who moves in with somebody. */
constexpr int FIRST = 26, LATER = 27;

/* The game's commands within a text: a length, a group and what to do. */
using namespace std::string_literals;
const std::string PLAIN = "\x1A\x05\x07\x00\x00"s, ASKS = "\x1A\x05\x07\x0B\x00"s, HAPPY = "\x1A\x05\x07\x19\x00"s,
                  LEAVES = "\x1A\x05\x07\x14\x00"s, CHOICE = "\x1A\x07\x02\x00\x00"s; // and which text comes after each
/* Where the European game keeps things: the talk with its file's name and the text's number, who plays, the players and
 * what they have done so far, and how far the start of the game is. */
constexpr u32 RAM = 0x02000000, RAM_SIZE = 0x400000, TALK = 0x021CD520, TALK_TEXT = 0x528, TALK_FILE = 0xA21, WHO = 0x021D3F14,
              PLAYERS = 0x021DAA04, PLAYER_SIZE = 0x228C, FLAGS = 0x21FC, JOB = 2, SINCE = 0x221E, SCENE = 0x021F0A5C,
              TODAY = 0x021DA994;
constexpr u32 COUNT = 41, REFUSED = COUNT + 1;
bool asks;

/* He still makes his offer and says where the shop is, but it is not settled yet: he asks. */
std::string ask(const std::string &text, bool first, const Words &words, int yes, int no) {
    const size_t settled = text.rfind(HAPPY), leaves = text.rfind(LEAVES);
    if (settled == std::string::npos || leaves == std::string::npos) return {};
    size_t come = text.find(PLAIN, settled);
    if (come == std::string::npos || come > leaves) return {};
    come += PLAIN.size();
    /* "It's official!" */
    if (first) come = text.find('\n', come) + 1;
    const std::string out = text.substr(0, settled) + PLAIN + text.substr(come, leaves - come) + ASKS + words.question + CHOICE
        + char(yes) + char(no) + "\n" + words.yes + "\n" + words.no;
    return out.size() <= text.size() ? out : std::string();
}

/* The file with his question, and with two more texts: what he says to either answer. */
bool with_question(talk::File &file, const Words &words) {
    if (file.count() != int(COUNT)) return false;
    const std::string offer = file.text(FIRST);
    const size_t leaves = offer.rfind(LEAVES);
    if (leaves == std::string::npos) return false;
    /* These first: they end the talk as the offer did so far, which from now on waits for a choice. */
    file.add(offer.substr(leaves), FIRST);
    file.add(PLAIN + words.pity + LEAVES + words.bye, FIRST);
    for (int n : {FIRST, LATER}) {
        const std::string own = ask(file.text(n), n == FIRST, words, COUNT, REFUSED);
        if (own.empty()) return false;
        file.change(n, own);
        file.follow(n, talk::NONE);
    }
    return true;
}
}

void offer(std::vector<uint8_t> &rom) {
    if (rom.size() < 0x200 || memcmp(&rom[12], "ADMP", 4) != 0) return;
    for (const Words &words : WORDS) {
        const std::string path = "script/"s + words.folder + "/message/sp/etc/sequence4_.bmg";
        talk::File file;
        if (file.read(rom::file(rom, path)) && with_question(file, words) && rom::replace(rom, path, file.write())) asks = true;
    }
}

void update(NDS &nds) {
    if (!asks) return;
    const u8 *ram = nds.MainRAM;
    auto word = [&](u32 at, int bytes) {
        u32 out = 0;
        for (int i = 0; i < bytes && at - RAM < RAM_SIZE - 4; i++) out |= u32(ram[at - RAM + i]) << i * 8;
        return out;
    };
    /* He has gone, and this is what he said last. */
    const u32 talk = word(TALK, 4), player = word(WHO, 1);
    if (word(SCENE, 4) || talk < RAM || talk - RAM > RAM_SIZE - 0x1000 || word(talk + TALK_TEXT, 4) != REFUSED || player > 3) return;
    if (memcmp(ram + talk - RAM + TALK_FILE + 11, "/message/sp/etc/sequence4_.bmg", 30) != 0) return;
    const u32 who = PLAYERS + player * PLAYER_SIZE, flags = word(who + FLAGS, 4);
    if (!(flags & JOB)) return;
    /* As the game does it once all the work is done, with the day, but nobody cheers about that on the way out of the shop. */
    nds.ARM9Write32(who + FLAGS, flags & ~JOB);
    nds.ARM9Write16(who + SINCE, u16(word(TODAY + 8, 1) | word(TODAY + 4, 1) << 8));
    nds.ARM9Write16(who + SINCE + 2, u16(word(TODAY, 1) | word(who + SINCE + 3, 1) << 8));
}
}
