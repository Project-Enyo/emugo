#include "visit.h"

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>
#include <zlib.h>

#include <algorithm>
#include <array>
#include <deque>
#include <set>
#include <iterator>
#include <memory>
#include <string>

#include "NDS.h"
#include "net.h"
#include "port.h"
#include "rom.h"
#include "talk.h"
#include "wfc.h"

using namespace melonDS;

namespace visit {
namespace {
constexpr uint16_t PORT = 24644; /* as in EmuGo!'s Ports.java */
constexpr int GREETING = 30; /* pictures between two */
constexpr int GUESTS = net::Network::CONSOLES - 1;
constexpr int SILENT = 60 * 10; /* pictures; EmuGo! notices it a little earlier */
constexpr size_t MOST_WAITING = 256;
constexpr char VERSION = 1;
enum : char { HELLO = 'H', FRAME = 'F' };

/* Where the European game keeps things: who plays, the players, and what each has for the online mode. That is who they
 * are there, and behind it their own friend code and those of 32 friends, each followed by their name and town. */
constexpr u32 RAM = 0x02000000, WHO = 0x021D3F14, PLAYERS = 0x021DAA04, PLAYER_SIZE = 0x228C, ONLINE = 0x1E10, NAMES = 0x2276;
constexpr u32 ONLINE_SIZE = 0x40, FIRST = 0x04, OWN = 0x10, PROFILE = 0x1C, GAME = 0x24, SUM = 0x3C, OWN_CODE = 0x40, FRIENDS = 0x50,
              FRIEND = 28, FRIEND_NAMES = 12;
constexpr int MOST_FRIENDS = 32, NAME = 8, TOWN = 2 + NAME;
/* What such an entry is: nothing, a friend code, a friend's number. */
constexpr u32 NUMBERS = 0x021F92FC;
constexpr u32 KIND = 0x1800, BY_CODE = 0x1000, BY_NUMBER = 0x1800, BY_THIS_DS = 0x800;
/* While he connects and after, the game goes by its own list of the friends, without the names, made when he began. */
constexpr u32 LIST_IN_USE = 0x021F7F7C, LIST = 0x021CFA3C, LISTED = 12;
/* The game's own mistake: an error of a calculation long ago that it takes for one of the network. */
constexpr u32 ERROR = 0x02203CEC, OUT_OF_RANGE = 34;
/* Where it logs in. The servers in here speak plain HTTP: nothing of this goes through a network as it is. */
constexpr u32 LOGINS[] = {0x0228F318, 0x0228F6F8, 0x022905A0};
const char SAFE[] = "https://nas.nintendowifi.net/ac", PLAIN[] = "http://nas.nintendowifi.net/ac";

bool known; /* the game */

/* The gatekeeper's words in the European game's languages, in its own (Western) characters. */
struct Words {
    const char *folder, *wait, *close, *fails;
};
const Words WORDS[] = {
    {"ENG", "Just a moment, please...", "Would you like to close\nthe gate?", "For some reason, I can't\nconnect to the other town."},
    {"FRN", "Patiente quelques\ninstants...", "Veux-tu fermer les portes?", "Je suis dans l'incapacit\351\nde me connecter \340 l'autre\nville."},
    {"GER", "Einen Moment bitte...", "M\366chtest du das Tor\nschlie\337en?", "Aus irgendeinem Grund kann\nich die andere Stadt nicht\nerreichen."},
    {"ITA", "Attendi un momento...", "Vuoi chiudere la porta?", "Per qualche ragione, non\nriesco a collegarmi\nall'altra citt\340."},
    {"SPN", "Un momento, por favor...", "\277Quieres cerrar el port\363n?", "Por alg\372n motivo, no puedo\nconectarme con el otro\npueblo."},
};
/* In gatekeeper_.bmg: what he offers at first and later, whom to invite or to visit, near or far away, and that he starts
 * with the one far away, which the game takes as the sign to get ready for that. After that he says that he connects. Then what he says if that fails, and that he is there if there is more to do. */
constexpr int OFFERS[] = {15, 34}, INVITE = 61, INVITES_FAR = 65, VISIT = 82, VISITS_FAR = 127, CONNECTS_HOST = 62, CONNECTS_GUEST = 91, CLOSE = 58, FAILS = 42,
              SETTINGS = 44, FIRST_ERROR = 131, LAST_ERROR = 139, OPENS = 108, AT_ONCE = 89, BYE = 57, TEXTS = 140;
constexpr int ENDS = 0xFE;
constexpr int FRIEND_CODE = 2; /* of the offers */
constexpr char COMMAND = 0x1A, CHOOSES = 2, FOUR = 6, FIVE = 7;

struct Player {
    wfc::Player online;
    std::string name, town; /* in the game's own letters, the town after its number */
};

/* Somebody else's game. For the host each has a port of their own on this device. */
struct Other {
    sockaddr_in at = {};
    int silent = SILENT; /* for so many pictures */
    Player player;
};

struct Link {
    int player = PORT_ALONE, socket = -1;
    sockaddr_in host = {};
    int count = 0;
    bool met = false; /* the game knows somebody here as a friend */
    std::unique_ptr<net::Network> network; /* the host has it */
    std::unique_ptr<wfc::Servers> servers;
    std::deque<std::string> waiting; /* for this console */
    std::array<Other, GUESTS> others; /* the host's guests; for a guest the host and the other guests */
} link_;

/* The towns of everybody met since the start. Whoever visits one has that town in memory in place of their own, with the
 * players who live there. */
std::set<std::string> abroad;
std::set<u32> strangers; /* and who they are */
Player own;

void transmit(const sockaddr_in &to, char kind, const std::string &data) {
    if (link_.socket < 0) return;
    const std::string all = kind + data;
    sendto(link_.socket, all.data(), all.size(), 0, reinterpret_cast<const sockaddr *>(&to), sizeof(to));
}

void arrive(const std::string &frame) {
    if (link_.waiting.size() < MOST_WAITING) link_.waiting.push_back(frame);
}

void close_link() {
    if (link_.socket >= 0) close(link_.socket);
    link_ = {};
}

void open_link(int player) {
    close_link();
    link_.player = player;
    link_.socket = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    link_.host.sin_family = AF_INET;
    link_.host.sin_port = htons(PORT);
    link_.host.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (player != PORT_HOST) return;
    const int yes = 1;
    setsockopt(link_.socket, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));
    if (bind(link_.socket, reinterpret_cast<const sockaddr *>(&link_.host), sizeof(link_.host)) != 0)
        Platform::Log(Platform::LogLevel::Error, "Visit: no socket: %s\n", strerror(errno));
    link_.network = std::make_unique<net::Network>();
    link_.servers = std::make_unique<wfc::Servers>(*link_.network);
    link_.network->deliver = [](int console, const std::string &frame) {
        if (console == 0) arrive(frame);
        else if (const Other &guest = link_.others[size_t(console - 1)]; guest.silent < SILENT) transmit(guest.at, FRAME, frame);
    };
}

u32 word(const u8 *at) { return u32(at[0]) | u32(at[1]) << 8 | u32(at[2]) << 16 | u32(at[3]) << 24; }
void set(NDS &nds, u32 at, u32 value) { nds.ARM9Write32(at, value); }

/* The number that the game has given the DS, in its settings: 43 bits for the one that the servers have confirmed, and as
 * many for the one it asked with. The servers here confirm it before it asks. The game reads the settings only once, when
 * it starts, and goes by its own copy from then on. */
u64 number_of(NDS &nds) {
    constexpr int BITS = 43;
    constexpr u64 ALL = (u64(1) << BITS) - 1;
    Firmware &firmware = nds.SPI.GetFirmware();
    u8 *copy = &nds.MainRAM[NUMBERS - RAM];
    u64 number = 0;
    bool changed = false;
    for (u32 page : {0x600u, 0x500u}) {
        u8 *at = firmware.Buffer() + firmware.Length() - page + 0xF0;
        const u64 low = word(at) | u64(word(at + 4)) << 32, high = word(at + 8);
        const u64 confirmed = low & ALL, asked = (low >> BITS | high << (64 - BITS)) & ALL;
        if (!number) number = confirmed ? confirmed : asked;
        if (confirmed || !asked) continue;
        const u64 both = low | asked;
        if (!memcmp(copy, at, 14)) {
            set(nds, NUMBERS, u32(both));
            set(nds, NUMBERS + 4, u32(both >> 32));
        }
        for (int i = 0; i < 8; i++) at[i] = u8(both >> i * 8);
        changed = true;
    }
    if (changed) {
        firmware.UpdateChecksums();
        Platform::WriteFirmware(firmware, 0, firmware.Length(), nds.UserData);
    }
    return number;
}

/* The gatekeeper remembers how to connect from the answer to "DS to DS or Nintendo WFC?". Nobody asks that now, so what the
 * game would do with the answer makes room for something shorter, done when he says that he connects: remember that it is
 * far away, then go on as always. Returns who the player is then, if he has just said so. His code is only in memory while there are gatekeepers. */
int far_away(NDS &nds) {
    int says = PORT_ALONE;
    struct Way {
        u32 answered, connects; /* the function, and what the game's list says to call when he connects */
        u8 way;
    };
    for (const Way &one : {Way{0x0225DEFC, 0x022605D8, 1}, Way{0x0225DF3C, 0x022605E4, 2}}) {
        constexpr u32 PATCHED = 0xA30454C2, SAID = 24;
        const u8 *code = &nds.MainRAM[one.answered - RAM], *entry = &nds.MainRAM[one.connects - RAM];
        constexpr u32 CONNECT = 0x0225E441;
        if (word(code + 4) == PATCHED && word(code + SAID)) {
            set(nds, one.answered + SAID, 0);
            says = one.way == 1 ? PORT_HOST : PORT_GUEST;
        }
        if (word(code) != 0xB082B510 || word(entry) != u32(one.way == 1 ? CONNECTS_HOST : CONNECTS_GUEST) || word(entry + 4) != CONNECT) continue;
        const u32 shorter[] = {
            0x4B032200u | one.way, /* movs r2, #way; ldr r3, [pc, #12] */
            0xA30454C2,            /* strb r2, [r0, r3]; adr r3, SAID */
            0x4B02601A,            /* str r2, [r3]; ldr r3, [pc, #8] */
            0x46C04718,            /* bx r3 */
            0x7E3, CONNECT, 0 /* SAID */,
        };
        for (u32 i = 0; i < std::size(shorter); i++) set(nds, one.answered + i * 4, shorter[i]);
        set(nds, one.connects + 4, one.answered | 1);
    }
    return says;
}

/* The title screen's menu for everything else, without the settings of the network. There are four of it, by how many live
 * in the town. Each has its lines, the text that follows for each, and their number. */
void without_settings(NDS &nds) {
    constexpr u8 SETTINGS_LINE = 14;
    struct Menu {
        u32 at, lines, next, count;
    };
    for (const Menu &one : {Menu{0x02297080, 0x02296E94, 0x02296E84, 4}, Menu{0x0229708C, 0x02296E68, 0x02296E6C, 3},
                            Menu{0x02297098, 0x02296E7C, 0x02296E98, 4}, Menu{0x022970A4, 0x02296EAC, 0x02296EB4, 5}}) {
        const u8 *ram = nds.MainRAM, *menu = &ram[one.at - RAM];
        const u32 line = one.count - 2; /* before "Never mind" */
        if (word(menu) != one.lines || word(menu + 4) != one.next || word(menu + 8) != one.count || ram[one.lines - RAM + line] != SETTINGS_LINE) continue;
        for (u32 list : {one.lines, one.next}) nds.ARM9Write8(list + line, ram[list - RAM + line + 1]);
        set(nds, one.at + 8, one.count - 1);
    }
}

/* What the game keeps for the online mode about whoever plays, or 0 before that is known. */
u32 online_of(const u8 *ram) {
    const u8 who = ram[WHO - RAM];
    if (who > 3) return 0;
    const u32 online = PLAYERS + who * PLAYER_SIZE + ONLINE;
    const u8 *at = &ram[online - RAM];
    return word(at) == ONLINE_SIZE && u32(crc32(0, at, SUM)) == word(at + SUM) ? online : 0;
}

/* Who plays here. Somebody without a friend code gets one, the way the game would after asking its server. The game also
 * wants the town to belong to this DS, so that is always so: towns move between devices. They are copied, too, and two with
 * the same code would be one for the game. So the code always follows from the DS and whoever plays, whatever it was before.
 * During a visit nothing here is about them, so they stay who they were. */
bool find_own(NDS &nds, bool &away) {
    const u8 *ram = nds.MainRAM;
    const std::string town(reinterpret_cast<const char *>(&ram[PLAYERS - RAM + NAMES]), TOWN);
    away = abroad.contains(town) && town != own.town;
    if (away) return own.online.profile != 0;
    const u32 online = online_of(ram);
    const u64 number = number_of(nds);
    if (!online || !number) return false;
    const u8 *at = &ram[online - RAM];
    const u32 high = BY_THIS_DS | u32(number >> 32);
    /* A copy of one's own town, where somebody else lives. */
    if (own.online.profile && own.online.profile != word(at + PROFILE) && strangers.contains(word(at + PROFILE))) {
        away = true;
        return true;
    }
    const char *names = reinterpret_cast<const char *>(&ram[online - ONLINE + NAMES - RAM]);
    const std::string who = net::big(u32(number >> 32), 4) + net::big(u32(number), 4) + std::string(names, TOWN + 2 + NAME);
    const u32 first = u32(crc32(0, reinterpret_cast<const u8 *>(who.data()), u32(who.size())));
    const bool registered = word(at + PROFILE) && word(at + OWN) == high && word(at + OWN + 4) == u32(number) && word(at + OWN + 8) == first;
    if (!registered) {
        for (u32 id : {FIRST, OWN}) {
            set(nds, online + id, high);
            set(nds, online + id + 4, u32(number));
            set(nds, online + id + 8, first);
        }
    }
    std::string code;
    for (int i = 0; i < 4; i++) code += char(at[GAME + 3 - i]);
    for (int i = 6; i >= 0; i--) code += "0123456789abcdefghijklmnopqrstuv"[word(at + OWN + 8) >> i * 5 & 31];
    if (!registered) {
        set(nds, online + PROFILE, wfc::profile_of(code));
        set(nds, online + OWN_CODE, BY_NUMBER);
        set(nds, online + OWN_CODE + 4, word(at + PROFILE));
        set(nds, online + OWN_CODE + 8, 0);
    }
    if (u32(crc32(0, at, SUM)) != word(at + SUM)) set(nds, online + SUM, u32(crc32(0, at, SUM)));
    /* Without this second sum the game registers once more before it connects. */
    u16 all = 0;
    for (u32 i = 0; i < OWN_CODE + 12; i += 2) all -= u16(at[i] | at[i + 1] << 8);
    if (word(at + OWN_CODE + 12) != all) set(nds, online + OWN_CODE + 12, all);
    own.online.profile = word(at + PROFILE);
    own.online.code = code;
    own.town.assign(names, TOWN);
    own.name.assign(names + TOWN + 2, NAME);
    return true;
}

/* Another player on the friends list, by the friend code: the number, and a sum of it and the game above that. */
void befriend(NDS &nds, const Player &one) {
    const u8 *ram = nds.MainRAM;
    const u32 online = PLAYERS + ram[WHO - RAM] * PLAYER_SIZE + ONLINE;
    int place = -1;
    for (int i = MOST_FRIENDS - 1; i >= 0; i--) {
        const u8 *at = &ram[online + FRIENDS + i * FRIEND - RAM];
        if (!(word(at) & KIND)) place = i;
    }
    const std::string names = one.name + one.town.substr(2);
    bool known = false;
    for (int i = 0; i < MOST_FRIENDS && !known; i++) {
        const u8 *at = &ram[online + FRIENDS + i * FRIEND - RAM];
        if (!(word(at) & KIND)) continue;
        known = word(at + 4) == one.online.profile;
        /* Or with the code from another device. */
        if (known || (!strangers.contains(word(at + 4)) && !memcmp(at + FRIEND_NAMES, names.data(), names.size()))) place = i;
    }
    if (place < 0) return;
    u8 sum = 0;
    for (int i = 0; i < 8; i++) {
        sum ^= i < 4 ? u8(one.online.profile >> i * 8) : u8(one.online.code[7 - i]);
        for (int bit = 0; bit < 8; bit++) sum = u8(sum << 1 ^ (sum & 0x80 ? 7 : 0));
    }
    const u32 entry = online + FRIENDS + place * FRIEND;
    if (!known) {
        set(nds, entry, BY_CODE);
        set(nds, entry + 4, one.online.profile);
        set(nds, entry + 8, sum & 0x7F);
    }
    /* Whoever is not on that list is taken off the server's list, too, and never shows up. */
    const u32 listed = LIST + place * LISTED;
    if (word(&ram[LIST_IN_USE - RAM]) == LIST && (!(word(&ram[listed - RAM]) & KIND) || word(&ram[listed + 4 - RAM]) != one.online.profile))
        for (u32 i = 0; i < LISTED; i += 4) set(nds, listed + i, word(&ram[entry + i - RAM]));
    for (u32 i = 0; i < names.size(); i++) nds.ARM9Write8(entry + FRIEND_NAMES + i, u8(names[i]));
}

/* The end of a command in a text, or 0 if there is none. */
size_t command(const std::string &text, size_t at) {
    return at + 1 < text.size() && text[at] == COMMAND ? at + std::max<size_t>(u8(text[at + 1]), 1) : 0;
}

/* Other words between the commands that a text begins and ends with: its color, and how long it stays. */
std::string within(const std::string &text, const std::string &words) {
    size_t begin = 0, last = 0, end = text.size();
    while (size_t next = command(text, begin)) begin = next;
    for (size_t i = begin; i < text.size();) {
        const size_t next = command(text, i);
        if (next) last = i;
        if (next == text.size()) end = last;
        i = next ? next : i + 1;
    }
    return text.substr(0, begin) + words + text.substr(end);
}

/* The same without one of its five choices. */
std::string without(const std::string &text, int choice) {
    size_t at = 0;
    while (at < text.size() && !(text[at] == COMMAND && text[at + 2] == CHOOSES)) at = command(text, at) ? command(text, at) : at + 1;
    if (at >= text.size() || text[at + 3] != FIVE) return {};
    std::string out = text;
    size_t line = command(text, at);
    for (int i = 0; i <= choice; i++) line = out.find('\n', line) + 1;
    const size_t end = out.find('\n', line);
    if (!line || end == std::string::npos) return {};
    out.erase(line, end + 1 - line);
    out.erase(at + 5 + choice, 1);
    out[at + 1]--;
    out[at + 3] = FOUR;
    return out;
}

/* Where the choice in a text begins. */
size_t choice(const std::string &text) {
    size_t at = 0;
    while (at < text.size() && !(text[at] == COMMAND && text[at + 2] == CHOOSES)) at = command(text, at) ? command(text, at) : at + 1;
    return at;
}

bool rewrite(talk::File &file, const Words &words) {
    if (file.count() != TEXTS) return false;
    for (int n : OFFERS) {
        const std::string text = without(file.text(n), FRIEND_CODE);
        if (text.empty()) return false;
        file.change(n, text);
    }
    /* "Understood! I shall now open the gate!" and "I will take care of that. It will take just a moment!", in two parts.
     * There is nothing to answer, see far_away(). */
    for (auto [says, first, second, then] : {std::array{OPENS, INVITE, INVITES_FAR, CONNECTS_HOST}, std::array{AT_ONCE, VISIT, VISITS_FAR, CONNECTS_GUEST}}) {
        const std::string text = file.text(says);
        size_t begin = 0;
        while (size_t next = command(text, begin)) begin = next;
        const size_t pause = text.find(COMMAND, begin);
        const size_t rest = pause == std::string::npos ? pause : text.find_first_not_of(" \n", command(text, pause));
        if (rest == std::string::npos) return false;
        file.change(first, text.substr(0, pause));
        file.follow(first, second);
        file.change(second, text.substr(rest));
        file.follow(second, then);
    }
    for (int n : {CONNECTS_HOST, CONNECTS_GUEST}) file.change(n, within(file.text(n), words.wait));
    const std::string close = file.text(CLOSE);
    file.change(CLOSE, words.close + close.substr(choice(close)));
    file.change(FAILS, words.fails);
    file.change(SETTINGS, file.text(BYE));
    file.follow(SETTINGS, ENDS);
    for (int n = FIRST_ERROR; n <= LAST_ERROR; n++) {
        file.change(n, words.fails);
        file.follow(n, ENDS);
    }
    return true;
}

std::string greeting(const Player &player) {
    return VERSION + net::big(player.online.profile, 4) + player.name + player.town + player.online.code;
}

bool read(const std::string &data, Player &player) {
    if (data.size() != 2 + 4 + NAME + TOWN + 11 || data[1] != VERSION) return false;
    player.online.profile = net::big(data, 2, 4);
    player.name = data.substr(6, NAME);
    player.town = data.substr(6 + NAME, TOWN);
    player.online.code = data.substr(6 + NAME + TOWN);
    return player.online.profile != 0;
}

/* The place for a player: the one they had, or a free one. */
Other *place(const Player &player) {
    Other *free = nullptr;
    for (Other &one : link_.others) {
        if (one.player.online.profile == player.online.profile) return &one;
        if (one.silent >= SILENT && !free) free = &one;
    }
    return free;
}

void take(const std::string &data, const sockaddr_in &from) {
    Player player;
    const bool greets = data[0] == HELLO && read(data, player);
    if (!link_.network) {
        if (data[0] == FRAME) arrive(data.substr(1));
        else if (Other *one = greets ? place(player) : nullptr) one->player = player, one->silent = 0;
        return;
    }
    for (int i = 0; i < GUESTS; i++) {
        Other &one = link_.others[size_t(i)];
        if (one.silent >= SILENT || one.at.sin_port != from.sin_port) continue;
        one.silent = 0;
        if (data[0] == FRAME) link_.network->frame(i + 1, data.substr(1));
        else if (greets) one.player = player, link_.servers->know(player.online);
        return;
    }
    if (Other *one = greets ? place(player) : nullptr) {
        *one = {from, 0, player};
        link_.servers->know(player.online);
    }
}
}

void offer(std::vector<uint8_t> &rom) {
    known = rom.size() > 0x200 && memcmp(&rom[12], "ADMP", 4) == 0;
    if (!known) return;
    for (const Words &words : WORDS) {
        const std::string path = std::string("script/") + words.folder + "/message/sp/npc/gatekeeper_.bmg";
        talk::File file;
        if (file.read(rom::file(rom, path)) && rewrite(file, words)) rom::replace(rom, path, file.write());
    }
}

void update(NDS &nds) {
    const int player = known ? port_player() : PORT_ALONE;
    if (player != link_.player) player == PORT_ALONE ? close_link() : open_link(player);
    if (const int role = known ? far_away(nds) : PORT_ALONE; role && player == PORT_ALONE) {
        /* The connection comes while he waits. By then the game has to know who this is: it would register over and over. */
        bool away = false;
        find_own(nds, away);
        port_role(role);
        port_play_together();
        port_role(PORT_ALONE);
    }
    if (known) without_settings(nds);
    if (player == PORT_ALONE) return;
    if (word(&nds.MainRAM[ERROR - RAM]) == OUT_OF_RANGE) set(nds, ERROR, 0);
    for (u32 at : LOGINS)
        if (memcmp(&nds.MainRAM[at - RAM], SAFE, sizeof(SAFE)) == 0)
            for (u32 i = 0; i < sizeof(PLAIN); i++) nds.ARM9Write8(at + i, u8(PLAIN[i]));
    for (Other &one : link_.others) one.silent = std::min(one.silent + 1, SILENT);

    char buffer[2048];
    sockaddr_in from;
    socklen_t length = sizeof(from);
    for (ssize_t size; (size = recvfrom(link_.socket, buffer, sizeof(buffer), 0, reinterpret_cast<sockaddr *>(&from), &length)) > 0; length = sizeof(from)) {
        take(std::string(buffer, size_t(size)), from);
    }
    if (link_.network) {
        link_.network->tick();
        link_.servers->tick();
    }
    if (link_.count++ % GREETING) return;
    bool away = false;
    if (!find_own(nds, away)) return;
    if (link_.servers) link_.servers->know(own.online);
    for (const Other &one : link_.others) {
        if (one.silent >= SILENT || one.player.online.profile == own.online.profile) continue;
        if (one.player.town != own.town) abroad.insert(one.player.town);
        strangers.insert(one.player.online.profile);
        if (!away) befriend(nds, one.player);
        link_.met = true;
    }
    if (!link_.network) return transmit(link_.host, HELLO, greeting(own));
    for (const Other &to : link_.others) {
        if (to.silent >= SILENT) continue;
        transmit(to.at, HELLO, greeting(own));
        for (const Other &one : link_.others)
            if (&one != &to && one.silent < SILENT) transmit(to.at, HELLO, greeting(one.player));
    }
}

int send(const uint8_t *data, int size) {
    const std::string frame(reinterpret_cast<const char *>(data), size_t(size));
    if (link_.network) link_.network->frame(0, frame);
    else if (link_.met) transmit(link_.host, FRAME, frame); /* before that the game would find nobody to visit */
    return size;
}

int receive(uint8_t *data) {
    if (link_.waiting.empty()) return 0;
    const std::string frame = link_.waiting.front();
    link_.waiting.pop_front();
    memcpy(data, frame.data(), frame.size());
    return int(frame.size());
}
}
