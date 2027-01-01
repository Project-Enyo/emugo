#include "wfc.h"

#include <math.h>
#include <stdlib.h>
#include <time.h>

#include <algorithm>
#include <array>

namespace wfc {
namespace {
constexpr int WEB = 80, FRIENDS = 29900, SEARCH = 28910, REPORTS = 27900, MEETINGS = 27901;
constexpr int PATIENCE = 60, TRIES = 10;
const std::string MEETS = "\xFD\xFC\x1E\x66\x6A\xB2", FROM_REPORTS = "\xFE\xFD";
/* What the game and the server both know, to scramble the list of towns. */
const std::string SECRET = "h2P9x6";

std::string hex(const std::string &data) {
    std::string out;
    for (uint8_t c : data) out += std::string() + "0123456789abcdef"[c >> 4] + "0123456789abcdef"[c & 15];
    return out;
}

std::string md5(std::string data) {
    const uint64_t bits = data.size() * 8;
    data += '\x80';
    while (data.size() % 64 != 56) data += '\0';
    for (int i = 0; i < 8; i++) data += char(bits >> i * 8);
    std::array<uint32_t, 4> all = {0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476};
    constexpr int TURNS[4][4] = {{7, 12, 17, 22}, {5, 9, 14, 20}, {4, 11, 16, 23}, {6, 10, 15, 21}};
    for (size_t at = 0; at < data.size(); at += 64) {
        auto [a, b, c, d] = all;
        for (int i = 0; i < 64; i++) {
            const int round = i / 16;
            const uint32_t mixed = round == 0 ? (b & c) | (~b & d) : round == 1 ? (d & b) | (~d & c) : round == 2 ? b ^ c ^ d : c ^ (b | ~d);
            const int from = (round == 0 ? i : round == 1 ? 5 * i + 1 : round == 2 ? 3 * i + 5 : 7 * i) % 16;
            uint32_t word = 0;
            for (int k = 0; k < 4; k++) word |= uint32_t(uint8_t(data[at + from * 4 + k])) << k * 8;
            const uint32_t sum = a + mixed + uint32_t(int64_t(fabs(sin(i + 1.0)) * 4294967296.0)) + word;
            const int turn = TURNS[round][i % 4];
            a = d;
            d = c;
            c = b;
            b += sum << turn | sum >> (32 - turn);
        }
        const uint32_t now[4] = {a, b, c, d};
        for (int i = 0; i < 4; i++) all[i] += now[i];
    }
    std::string out;
    for (uint32_t v : all)
        for (int i = 0; i < 4; i++) out += char(v >> i * 8);
    return out;
}

/* Base 64 as Nintendo writes it. */
constexpr char DIGITS[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.-";
std::string packed(const std::string &text) {
    std::string out;
    for (size_t i = 0; i < text.size(); i += 3) {
        const uint32_t three = net::big(text, i, 3);
        for (int k = 0; k < 4; k++) out += i + k <= text.size() ? DIGITS[three >> (18 - k * 6) & 63] : '*';
    }
    return out;
}
std::string unpacked(const std::string &text) {
    std::string out;
    uint32_t bits = 0;
    int count = 0;
    for (char c : text) {
        const size_t digit = std::string(DIGITS).find(c == '+' ? '.' : c == '/' ? '-' : c);
        if (digit == std::string::npos) break;
        bits = bits << 6 | uint32_t(digit);
        if ((count += 6) >= 8) out += char(bits >> (count -= 8));
    }
    return out;
}

/* A number as the servers write it, the lowest digit last. */
std::string digits32(uint64_t value) {
    std::string out;
    for (; value; value >>= 5) out.insert(out.begin(), "0123456789abcdefghijklmnopqrstuv"[value & 31]);
    return out;
}

std::vector<std::string> split(const std::string &text, char at) {
    std::vector<std::string> out(1);
    for (char c : text) {
        if (c == at) out.emplace_back();
        else out.back() += c;
    }
    return out;
}

/* The scrambling that GameSpy calls type X, after Luigi Auriemma's description of it (enctypex_decoder, GPL 2 or later). */
class Scramble {
    uint8_t key[261];

    int pick(int most, const std::string &seed, int &sum, size_t &next) {
        if (!most) return 0;
        int mask = 1;
        while (mask < most) mask = mask << 1 | 1;
        for (int tries = 1;; tries++) {
            sum = key[sum & 255] + uint8_t(seed[next++]);
            if (next >= seed.size()) next = 0, sum += int(seed.size());
            int out = sum & mask;
            if (tries > 11) out %= most;
            if (out <= most) return out;
        }
    }

public:
    explicit Scramble(const std::string &seed) {
        for (int i = 0; i < 256; i++) key[i] = uint8_t(i);
        int sum = 0;
        size_t next = 0;
        for (int i = 255; i >= 0; i--) std::swap(key[i], key[pick(i, seed, sum, next)]);
        for (int i = 0; i < 4; i++) key[256 + i] = key[i * 2 + 1];
        key[260] = key[sum & 255];
    }

    uint8_t operator()(uint8_t in) {
        uint8_t &a = key[256], &b = key[257], &c = key[258], &before = key[259], &after = key[260];
        const uint8_t kept = key[a];
        a++;
        b += kept;
        const uint8_t other = key[after];
        key[after] = key[b];
        key[b] = key[before];
        key[before] = key[a];
        key[a] = other;
        c += key[other];
        const uint8_t one = key[uint8_t(key[c] + key[a])];
        const uint8_t two = key[key[uint8_t(key[before] + key[b] + key[after])]];
        const uint8_t out = in ^ one ^ two;
        after = out;
        before = in;
        return out;
    }
};

std::string scrambled(const std::string &data, std::string challenge) {
    /* A head with something random in it, whose end is the seed. */
    constexpr int HEAD = 7, SEED = 13;
    std::string head;
    for (int i = 0; i < HEAD + SEED; i++) head += char(i * 37 + 11);
    head[0] = char((HEAD - 2) ^ 0xEC);
    head[1] = head[2] = 0;
    head[HEAD - 1] = char(SEED ^ 0xEA);
    for (int i = 0; i < SEED; i++) challenge[SECRET[i % SECRET.size()] * i & 7] ^= challenge[i & 7] ^ head[HEAD + i];
    Scramble scramble(challenge);
    for (uint8_t c : data) head += char(scramble(c));
    return head;
}

/* The console sends numbers of this kind with the low byte first. */
std::string number(uint32_t ip) { return std::to_string(int32_t(__builtin_bswap32(ip))); }
}

uint32_t profile_of(const std::string &code) {
    const std::string sum = md5("EmuGo!" + code);
    /* Short enough for a friend code, and none of the first ones, which others may have. */
    return (net::big(sum, 0, 4) & 0x3FFFFFFF) | 0x40000000;
}

struct Servers::Login {
    std::string user, code, challenge;
};

/* ---- The web: is there a connection, and who logs in ---- */

struct Servers::Web : net::Talk {
    Servers &servers;
    std::string in;
    explicit Web(Servers &servers) : servers(servers) {}

    void got(const std::string &data) override {
        in += data;
        const size_t head = in.find("\r\n\r\n");
        if (head == std::string::npos || ends) return;
        if (in.compare(0, 5, "POST ") != 0) return answer("X-Organization: Nintendo\r\n", "ok");
        size_t length = 0;
        if (const size_t at = in.find("Content-Length: "); at < head) length = size_t(atoi(in.c_str() + at + 16));
        if (in.size() < head + 4 + length) return;
        std::map<std::string, std::string> says;
        for (const std::string &one : split(in.substr(head + 4, length), '&'))
            if (const size_t is = one.find('='); is != std::string::npos) says[one.substr(0, is)] = unpacked(one.substr(is + 1));

        std::vector<std::pair<std::string, std::string>> out = {{"retry", "0"}};
        if (says["action"] == "acctcreate") {
            const uint64_t user = uint64_t(net::big(md5(servers.some(16)), 0, 4)) | uint64_t(1) << 41;
            out.insert(out.end(), {{"returncd", "002"}, {"userid", std::to_string(user)}});
        } else {
            const std::string ticket = "NDS" + servers.some(80), challenge = servers.some(8);
            servers.logins[ticket] = {says["userid"], says["gsbrcd"], challenge};
            out.insert(out.end(), {{"returncd", "001"}, {"locator", "gamespy.com"}, {"challenge", challenge}, {"token", ticket}});
        }
        out.emplace_back("datetime", "20070101000000");
        std::string text;
        for (const auto &[name, value] : out) text += (text.empty() ? "" : "&") + name + "=" + packed(value);
        answer("NODE: wifiappe1\r\n", text + "\r\n");
    }

    void answer(const std::string &more, const std::string &text) {
        out = "HTTP/1.0 200 OK\r\nContent-Type: text/plain\r\n" + more + "Content-Length: " + std::to_string(text.size())
            + "\r\nConnection: close\r\n\r\n" + text;
        ends = true;
    }
};

/* ---- Friends: who is there and what they are doing ---- */

struct Servers::Friends : net::Talk {
    Servers &servers;
    std::string in, challenge, session, user, name, status = "0", doing, where;
    uint32_t profile = 0;
    std::vector<uint32_t> asked; /* whom it wants as friends */
    std::vector<uint32_t> told; /* who has heard of that */

    explicit Friends(Servers &servers) : servers(servers), challenge(servers.some(10)) {
        out = "\\lc\\1\\challenge\\" + challenge + "\\id\\1\\final\\";
        servers.friends.push_back(this);
    }
    ~Friends() override {
        std::erase(servers.friends, this);
        if (status == "0") return;
        status = "0";
        for (Friends *other : servers.friends) other->hear(*this);
    }

    Friends *find(uint32_t whom) const {
        for (Friends *other : servers.friends)
            if (other != this && other->profile == whom) return other;
        return nullptr;
    }

    void message(int kind, uint32_t from, const std::string &text) {
        out += "\\bm\\" + std::to_string(kind) + "\\f\\" + std::to_string(from) + (kind == 2 || kind == 4 ? "\\date\\1167609600" : "")
            + "\\msg\\" + text + "\\final\\";
    }
    void hear(const Friends &other) {
        if (status == "0" || !other.profile) return;
        message(100, other.profile, other.status == "0" ? "|s|0|ss|Offline"
            : "|s|" + other.status + "|ss|" + other.doing + "|ls|" + other.where + "|ip|" + number(other.who.ip) + "|p|0|qm|0");
    }
    /* Asks the others on behalf of those who want to be their friends. */
    void introduce() {
        for (Friends *one : servers.friends)
            for (uint32_t whom : one->asked)
                if (Friends *other = one->find(whom); other && other->status != "0" && std::ranges::find(one->told, whom) == one->told.end()) {
                    one->told.push_back(whom);
                    other->message(2, one->profile, "\r\n\r\n|signed|" + hex(md5(servers.some(8))));
                }
    }

    void got(const std::string &data) override {
        in += data;
        for (size_t end; (end = in.find("\\final\\")) != std::string::npos; in.erase(0, end + 7)) {
            const std::vector<std::string> parts = split(in.substr(0, end), '\\');
            std::map<std::string, std::string> says;
            for (size_t i = 1; i < parts.size(); i += 2) says[parts[i]] = i + 1 < parts.size() ? parts[i + 1] : "";
            if (parts.size() > 1) take(parts[1], says);
        }
    }

    void take(const std::string &what, std::map<std::string, std::string> &says) {
        const auto profile_in = [&](const char *key) { return uint32_t(strtoul(says[key].c_str(), nullptr, 10)); };
        if (what == "login") {
            const auto login = servers.logins.find(says["authtoken"]);
            if (login == servers.logins.end()) {
                out += "\\error\\\\err\\266\\fatal\\\\errmsg\\Unknown ticket\\id\\1\\final\\";
                return;
            }
            const auto &[number, code, its] = login->second;
            const std::string mixed = hex(md5(its));
            const auto known = servers.profiles.find(code);
            /* The same console again: the old connection is dead. */
            const uint32_t own = known != servers.profiles.end() ? known->second : profile_of(code);
            if (Friends *old = find(own)) old->profile = 0, old->status = "0", old->ends = true;
            profile = own;
            user = number;
            name = digits32(strtoull(user.c_str(), nullptr, 10)) + code;
            session = std::to_string(1000000 + ++servers.count);
            out += "\\lc\\2\\sesskey\\" + session + "\\proof\\"
                + hex(md5(mixed + std::string(48, ' ') + says["authtoken"] + challenge + says["challenge"] + mixed)) + "\\userid\\" + user
                + "\\profileid\\" + std::to_string(profile) + "\\uniquenick\\" + name + "\\lt\\" + servers.some(22) + "__\\id\\" + says["id"]
                + "\\final\\";
        } else if (what == "status") {
            const bool first = status == "0";
            status = says["status"];
            doing = says["statstring"];
            where = says["locstring"];
            for (Friends *other : servers.friends)
                if (other != this) {
                    other->hear(*this);
                    if (first && other->status != "0") hear(*other);
                }
            introduce();
        } else if (what == "addbuddy") {
            const uint32_t whom = profile_in("newprofileid");
            if (std::ranges::find(asked, whom) == asked.end()) asked.push_back(whom);
            introduce();
            if (Friends *other = find(whom)) hear(*other);
        } else if (what == "authadd") {
            Friends *other = find(profile_in("fromprofileid"));
            if (!other) return;
            for (auto [one, two] : {std::pair(this, other), std::pair(other, this)}) {
                one->message(1, two->profile, "I have authorized your request to add me to your list");
                one->message(4, two->profile, "");
                one->hear(*two);
            }
        } else if (what == "getprofile") {
            const uint32_t whom = profile_in("profileid");
            const Friends *other = find(whom);
            const Friends &one = other ? *other : *this;
            out += "\\pi\\\\profileid\\" + std::to_string(whom) + "\\nick\\" + one.name + "\\userid\\" + one.user + "\\email\\" + one.name
                + "@nds\\sig\\" + hex(md5(servers.some(8))) + "\\uniquenick\\" + one.name + "\\pid\\11\\lastname\\" + one.name
                + "\\lon\\0.000000\\lat\\0.000000\\loc\\\\id\\" + says["id"] + "\\final\\";
        } else if (what == "bm") {
            if (Friends *other = find(profile_in("t"))) {
                other->message(1, profile, says["msg"]);
                other->hear(*this);
                hear(*other);
            }
        } else if (what == "ka") {
            out += "\\ka\\\\final\\";
        } else if (what == "logout") {
            ends = true;
        }
    }
};

/* ---- The list of towns ---- */

struct Servers::Search : net::Talk {
    Servers &servers;
    std::string in;
    explicit Search(Servers &servers) : servers(servers) {}

    void got(const std::string &data) override {
        in += data;
        for (size_t size; in.size() >= 3 && (size = std::max(net::big(in, 0, 2), 3u)) <= in.size(); in.erase(0, size)) {
            if (in[2] == 0) list(in.substr(9, size - 9));
            else if (in[2] == 2 && size > 9) pass({net::big(in, 3, 4), uint16_t(net::big(in, 7, 2))}, in.substr(9, size - 9));
        }
    }

    void list(const std::string &asks) {
        /* Two names of the game, eight letters for the scrambling, and what is looked for. */
        size_t at = 0;
        auto next = [&] {
            const size_t end = std::min(asks.find('\0', at), asks.size());
            const std::string text = asks.substr(std::min(at, asks.size()), end - at);
            at = end + 1;
            return text;
        };
        next();
        next();
        if (at + 8 > asks.size()) return;
        const std::string challenge = asks.substr(at, 8);
        at += 8;
        const std::string whom = next(), wanted = next();
        std::vector<std::string> fields;
        for (const std::string &one : split(wanted, '\\'))
            if (!one.empty()) fields.push_back(one);

        std::string text = net::big(who.ip, 4) + net::big(who.port, 2);
        if (!fields.empty()) {
            text += char(fields.size());
            text += '\0';
            for (const std::string &one : fields) text += one + std::string(2, '\0');
            const size_t is = whom.find("dwc_pid = ");
            const std::string profile = is == std::string::npos ? "" : std::to_string(strtoul(whom.c_str() + is + 10, nullptr, 10));
            for (const auto &[_, town] : servers.consoles) {
                const auto pid = town.says.find("dwc_pid");
                if (pid == town.says.end() || pid->second != profile) continue;
                /* With both of its addresses, the way there over the server, and the fields that follow. */
                text += char(0x02 | 0x04 | 0x08 | 0x10 | 0x20 | 0x40);
                for (int i = 0; i < 2; i++) text += net::big(town.at.ip, 4) + net::big(town.at.port, 2);
                text += net::big(0, 4);
                for (const std::string &one : fields) {
                    const auto value = town.says.find(one);
                    text += '\xFF' + (value == town.says.end() ? "" : value->second) + '\0';
                }
            }
            text += '\0' + net::big(0xFFFFFFFF, 4);
        }
        out += scrambled(text, challenge);
    }

    /* A word for another console: it gets that where it reports to. */
    void pass(net::Address to, const std::string &data) {
        for (const auto &[number, console] : servers.consoles)
            if (console.at == to) {
                const std::string id = net::big(++servers.count | 0x40000000, 4);
                const std::string message = FROM_REPORTS + '\x06' + number + id + data;
                servers.messages[id] = {to, message, 0, 0};
                servers.network.send(REPORTS, to, message);
                return;
            }
    }
};

/* ---- What consoles report, and how two of them meet ---- */

Servers::Servers(net::Network &network) : network(network) {
    network.accept = [this](uint16_t port) -> std::unique_ptr<net::Talk> {
        if (port == WEB) return std::make_unique<Web>(*this);
        if (port == FRIENDS) return std::make_unique<Friends>(*this);
        if (port == SEARCH) return std::make_unique<Search>(*this);
        return nullptr;
    };
    network.packet = [this](uint16_t port, net::Address from, const std::string &data) {
        if (port == REPORTS) reports(from, data);
        else if (port == MEETINGS) meet(from, data);
    };
}
Servers::~Servers() = default;

void Servers::know(const Player &player) { profiles[player.code] = player.profile; }

std::string Servers::some(int length) {
    std::string out;
    while (int(out.size()) < length)
        for (uint8_t c : md5("some" + std::to_string(++count) + std::to_string(time(nullptr)))) out += DIGITS[c % 52];
    return out.substr(0, length);
}

void Servers::reports(net::Address from, const std::string &data) {
    if (data.empty()) return;
    if (data[0] == 9) { /* Is the game still served? */
        network.send(REPORTS, from, FROM_REPORTS + '\x09' + net::big(0, 4));
        return;
    }
    if (data.size() < 5) return;
    const std::string number = data.substr(1, 4);
    if (data[0] == 3) {
        std::map<std::string, std::string> says;
        const std::vector<std::string> parts = split(data.substr(5), '\0');
        for (size_t i = 0; i + 1 < parts.size() && !parts[i].empty(); i += 2) says[parts[i]] = parts[i + 1];
        if (says["statechanged"] == "2") {
            consoles.erase(number);
            return;
        }
        Console &console = consoles[number];
        console.at = from;
        console.says = says;
        if (console.asked) return;
        console.asked = true;
        /* It learns its own address from this. */
        std::string own = hex(net::big(from.ip, 4) + net::big(from.port, 2));
        for (char &c : own) c = char(toupper(c));
        network.send(REPORTS, from, FROM_REPORTS + '\x01' + number + some(6) + "00" + own + '\0');
    } else if (data[0] == 1) {
        network.send(REPORTS, from, FROM_REPORTS + '\x0A' + number);
    } else if (data[0] == 7) {
        messages.erase(data.substr(5, 4));
    }
}

/* Both say that they want to meet, each from two of its ports. Then they are told where the other one is. */
void Servers::meet(net::Address from, const std::string &data) {
    if (data.size() < 14 || data.compare(0, 6, MEETS) != 0) return;
    const std::string number = data.substr(8, 4);
    const int port = data[12] & 1, side = data[13] & 1;
    if (data[7] == 0) {
        std::string answer = data.substr(0, 14) + net::big(0xFFFF6D16, 4) + net::big(0xB57DEA, 3);
        answer[7] = 1;
        network.send(MEETINGS, from, answer);
        Meeting &meeting = meetings[number];
        const bool complete = meeting.there[0][0] && meeting.there[1][0];
        meeting.at[side][port] = from;
        meeting.there[side][port] = true;
        if (!complete && meeting.there[0][0] && meeting.there[1][0]) introduce(number, meeting);
    } else if (data[7] == 6) {
        const auto meeting = meetings.find(number);
        if (meeting == meetings.end()) return;
        for (int i = 0; i < 2; i++)
            if (from.ip == meeting->second.at[i][0].ip) meeting->second.told[i] = true;
    }
}

void Servers::introduce(const std::string &number, Meeting &meeting) {
    for (int side = 0; side < 2; side++)
        for (int port = 0; port < 2; port++)
            if (!meeting.told[side] && meeting.there[side][port]) {
                const net::Address other = meeting.at[!side][0];
                network.send(MEETINGS, meeting.at[side][port], MEETS + "\x02\x05" + number + net::big(other.ip, 4) + net::big(other.port, 2) + net::big(0x4200, 2));
            }
}

void Servers::tick() {
    for (auto it = messages.begin(); it != messages.end();) {
        Message &message = it->second;
        const bool again = ++message.waited > PATIENCE;
        if (again && ++message.tries > TRIES) {
            it = messages.erase(it);
            continue;
        }
        if (again) {
            message.waited = 0;
            network.send(REPORTS, message.to, message.data);
        }
        ++it;
    }
    for (auto it = meetings.begin(); it != meetings.end();) {
        Meeting &meeting = it->second;
        const bool again = ++meeting.waited > PATIENCE;
        if (again && ++meeting.tries > TRIES * 3) {
            it = meetings.erase(it);
            continue;
        }
        if (again) {
            meeting.waited = 0;
            if (meeting.there[0][0] && meeting.there[1][0] && !(meeting.told[0] && meeting.told[1])) introduce(it->first, meeting);
        }
        ++it;
    }
}
}
