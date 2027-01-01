/* The internet as a few DS consoles see it, without any: it hands out addresses, answers for every name, carries packets
 * from console to console and connections to whoever is asked. Nothing of it leaves the add-on. */
#pragma once

#include <stdint.h>

#include <functional>
#include <list>
#include <memory>
#include <string>

namespace net {
struct Address {
    uint32_t ip = 0;
    uint16_t port = 0;
    bool operator==(const Address &) const = default;
};

/* As they are sent: the high byte first. */
std::string big(uint32_t value, int bytes);
uint32_t big(const std::string &data, size_t at, int bytes);

/* One end of a connection to the server. */
class Talk {
public:
    virtual ~Talk() = default;
    virtual void got(const std::string &data) = 0;
    Address who; /* the console */
    std::string out; /* what is still to be sent */
    bool ends = false; /* once that is sent */
};

class Network {
public:
    static constexpr int CONSOLES = 4;
    /* Every name leads there. */
    static constexpr uint32_t SERVER = 0x0A090001;
    /* Each has a public address of its own, so nobody takes the others for neighbours behind the same router. */
    static uint32_t address(int console) { return 0x0A000002 | uint32_t(console + 1) << 8; }

    /* What the network does with the rest: gives a console a packet, takes a connection (or none), and a packet to the server. */
    std::function<void(int console, const std::string &frame)> deliver;
    std::function<std::unique_ptr<Talk>(uint16_t port)> accept;
    std::function<void(uint16_t port, Address from, const std::string &data)> packet;

    /* An Ethernet packet from a console. */
    void frame(int console, const std::string &data);
    /* 60 times a second. */
    void tick();
    /* UDP from the server. */
    void send(uint16_t port, Address to, const std::string &data);

private:
    struct Flow {
        Address peer;
        uint16_t port;
        uint32_t sent_to = 0, got_to = 0; /* what the console has confirmed, and the next that it sends */
        size_t under_way = 0; /* of what is to be sent */
        uint32_t window = 0;
        bool open = false, end_sent = false, end_known = false, peer_ended = false;
        int waited = 0, tries = 0, idle = 0;
        std::unique_ptr<Talk> talk;
    };
    std::string macs[CONSOLES];
    std::list<Flow> flows;
    uint16_t number = 0;

    void ip(int protocol, uint32_t from, uint32_t to, std::string data);
    void ethernet(int console, int type, const std::string &data);
    void udp(int console, uint32_t to, const std::string &data);
    void dhcp(int console, const std::string &data);
    void dns(Address from, const std::string &data);
    void tcp(uint32_t from, uint32_t to, const std::string &data);
    void segment(const Flow &flow, int flags, uint32_t at, const std::string &data);
    void pump();
};
}
