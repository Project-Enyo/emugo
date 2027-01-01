/* What Wild World asks Nintendo's and GameSpy's servers for when friends visit each other: a login, who is there, where
 * their town can be reached. Everybody who comes here is taken for a friend, and nothing is kept. */
#pragma once

#include <stdint.h>

#include <map>
#include <string>
#include <vector>

#include "net.h"

namespace wfc {
/* A player as the servers know them: by the number in the friend code, and by the save's own name for its owner. */
struct Player {
    uint32_t profile = 0;
    std::string code; /* the game's four letters and seven more */
};
/* The number for somebody who has none yet: always the same for the same save. */
uint32_t profile_of(const std::string &code);

class Servers {
public:
    explicit Servers(net::Network &network);
    /* Has to be said before they log in. */
    void know(const Player &player);

private:
    struct Login;
    struct Web;
    struct Friends;
    struct Search;
    /* A town with its gate open, or a console that looks for one. */
    struct Console {
        net::Address at;
        std::map<std::string, std::string> says;
        bool asked = false;
    };
    struct Message {
        net::Address to;
        std::string data;
        int waited, tries;
    };
    struct Meeting {
        net::Address at[2][2]; /* of the guest and the host: the game's own and the one it only asks from */
        bool there[2][2] = {}, told[2] = {};
        int waited = 0, tries = 0;
    };

    net::Network &network;
    std::map<std::string, uint32_t> profiles;
    std::map<std::string, Login> logins; /* by their tickets */
    std::vector<Friends *> friends; /* who is logged in */
    std::map<std::string, Console> consoles; /* by the number they give themselves */
    std::map<std::string, Message> messages;
    std::map<std::string, Meeting> meetings;
    uint32_t count = 0;

    std::string some(int length);
    void reports(net::Address from, const std::string &data);
    void meet(net::Address from, const std::string &data);
    void introduce(const std::string &number, Meeting &meeting);

public:
    ~Servers();
    /* 60 times a second. */
    void tick();
};
}
