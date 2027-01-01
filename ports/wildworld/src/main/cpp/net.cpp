#include "net.h"

#include <algorithm>

namespace net {
namespace {
constexpr int IPV4 = 0x0800, ARP = 0x0806, TCP = 6, UDP = 17;
constexpr int FIN = 1, SYN = 2, RST = 4, PSH = 8, ACK = 16;
constexpr size_t SEGMENT = 1024;
constexpr int PATIENCE = 40, TRIES = 12, FORGOTTEN = 60 * 60 * 10; /* ticks, how often, ticks */
const std::string GATEWAY("\x02\x45\x6D\x75\x47\x6F", 6);

uint32_t sum(const std::string &data, uint32_t start) {
    for (size_t i = 0; i < data.size(); i++) start += uint32_t(uint8_t(data[i])) << (i % 2 ? 0 : 8);
    while (start >> 16) start = (start & 0xFFFF) + (start >> 16);
    return start;
}
void check(std::string &data, size_t at, uint32_t start) { data.replace(at, 2, big(~sum(data, start) & 0xFFFF, 2)); }
/* What TCP and UDP add to their sum: the addresses, the protocol and the length. */
uint32_t pseudo(int protocol, uint32_t from, uint32_t to, size_t size) {
    return sum(big(from, 4) + big(to, 4), uint32_t(protocol + size));
}
}

std::string big(uint32_t value, int bytes) {
    std::string out;
    while (bytes--) out += char(value >> bytes * 8);
    return out;
}

uint32_t big(const std::string &data, size_t at, int bytes) {
    uint32_t out = 0;
    for (int i = 0; i < bytes; i++) out = out << 8 | (at + i < data.size() ? uint8_t(data[at + i]) : 0);
    return out;
}

void Network::ethernet(int console, int type, const std::string &data) {
    if (macs[console].empty()) return;
    std::string out = macs[console] + GATEWAY + big(type, 2) + data;
    if (out.size() < 60) out.resize(60);
    deliver(console, out);
}

void Network::ip(int protocol, uint32_t from, uint32_t to, std::string data) {
    std::string head = big(0x4500, 2) + big(uint32_t(20 + data.size()), 2) + big(number++, 2) + big(0x4000, 2) + big(64 << 8 | protocol, 2)
        + big(0, 2) + big(from, 4) + big(to, 4);
    check(head, 10, 0);
    const size_t at = protocol == TCP ? 16 : 6;
    check(data, at, pseudo(protocol, from, to, data.size()));
    for (int i = 0; i < CONSOLES; i++)
        if (to == address(i)) ethernet(i, IPV4, head + data);
}

void Network::send(uint16_t port, Address to, const std::string &data) {
    ip(UDP, SERVER, to.ip, big(port, 2) + big(to.port, 2) + big(uint32_t(8 + data.size()), 2) + big(0, 2) + data);
}

void Network::frame(int console, const std::string &data) {
    if (data.size() < 34) return;
    macs[console] = data.substr(6, 6);
    const int type = big(data, 12, 2);
    if (type == ARP) {
        /* Everybody but itself is behind the router. */
        const uint32_t target = big(data, 38, 4);
        if (big(data, 20, 2) == 1 && target != address(console) && target != big(data, 28, 4))
            ethernet(console, ARP, big(0x0001, 2) + big(IPV4, 2) + big(0x0604, 2) + big(2, 2) + GATEWAY + big(target, 4) + data.substr(22, 10));
        return;
    }
    if (type != IPV4) return;
    const size_t head = (data[14] & 15) * 4, size = big(data, 16, 2);
    if (size < head || 14 + size > data.size()) return;
    const uint32_t from = big(data, 26, 4), to = big(data, 30, 4);
    const std::string inner = data.substr(14 + head, size - head);
    const int protocol = uint8_t(data[23]);
    for (int i = 0; i < CONSOLES; i++)
        if (to == address(i)) return i == console ? void() : ethernet(i, IPV4, data.substr(14, size));
    if (protocol == UDP && inner.size() >= 8) {
        const uint16_t port = uint16_t(big(inner, 2, 2));
        const Address who = {from, uint16_t(big(inner, 0, 2))};
        if (port == 67) dhcp(console, inner.substr(8));
        else if (from != address(console)) return;
        else if (port == 53) dns(who, inner.substr(8));
        else packet(port, who, inner.substr(8));
        pump();
    } else if (protocol == TCP && inner.size() >= 20 && from == address(console)) {
        tcp(from, to, inner);
        pump();
    }
}

void Network::dhcp(int console, const std::string &data) {
    if (data.size() < 240) return;
    int kind = 0;
    for (size_t i = 240; i + 2 < data.size() && uint8_t(data[i]) != 255; i += data[i] ? 2 + uint8_t(data[i + 1]) : 1)
        if (data[i] == 53) kind = data[i + 2];
    if (kind != 1 && kind != 3) return;
    const uint32_t own = address(console), router = (own & ~0xFFu) | 1;
    std::string out = big(0x02010600, 4) + data.substr(4, 8) + big(0, 4) + big(own, 4) + big(router, 4) + big(0, 4) + data.substr(28, 16);
    out.resize(236);
    out += big(0x63825363, 4) + big(53 << 8 | 1, 2) + char(kind == 1 ? 2 : 5) + big(54 << 8 | 4, 2) + big(router, 4) + big(51 << 8 | 4, 2)
        + big(86400, 4) + big(1 << 8 | 4, 2) + big(0xFFFFFF00, 4) + big(3 << 8 | 4, 2) + big(router, 4) + big(6 << 8 | 4, 2) + big(SERVER, 4) + '\xFF';
    out.resize(300);
    const std::string packet = big(67, 2) + big(68, 2) + big(uint32_t(8 + out.size()), 2) + big(0, 2) + out;
    /* It does not know its address yet. */
    std::string head = big(0x4500, 2) + big(uint32_t(20 + packet.size()), 2) + big(number++, 2) + big(0, 2) + big(64 << 8 | UDP, 2) + big(0, 2)
        + big(router, 4) + big(0xFFFFFFFF, 4);
    check(head, 10, 0);
    ethernet(console, IPV4, head + packet);
}

void Network::dns(Address from, const std::string &data) {
    size_t end = 12;
    while (end < data.size() && data[end]) end += 1 + uint8_t(data[end]);
    end += 5;
    if (end > data.size()) return;
    send(53, from, data.substr(0, 2) + big(0x81800001, 4) + big(0x00010000, 4) + big(0, 2) + data.substr(12, end - 12)
             + big(0xC00C0001, 4) + big(1, 2) + big(60, 4) + big(4, 2) + big(SERVER, 4));
}

void Network::segment(const Flow &flow, int flags, uint32_t at, const std::string &data) {
    const bool syn = flags & SYN;
    std::string out = big(flow.port, 2) + big(flow.peer.port, 2) + big(at, 4) + big(flow.got_to, 4) + big((syn ? 6 : 5) << 12 | flags, 2)
        + big(8192, 2) + big(0, 4);
    if (syn) out += big(0x0204, 2) + big(SEGMENT, 2);
    ip(TCP, SERVER, flow.peer.ip, out + data);
}

void Network::tcp(uint32_t from, uint32_t, const std::string &data) {
    const Address who = {from, uint16_t(big(data, 0, 2))};
    const uint16_t port = uint16_t(big(data, 2, 2));
    uint32_t at = big(data, 4, 4);
    const uint32_t confirmed = big(data, 8, 4);
    const size_t head = (uint8_t(data[12]) >> 4) * 4;
    const int flags = uint8_t(data[13]);
    if (head < 20 || head > data.size()) return;
    std::string inner = data.substr(head);
    auto flow = std::find_if(flows.begin(), flows.end(), [&](const Flow &f) { return f.peer == who && f.port == port; });
    if (flags & RST) {
        if (flow != flows.end()) flows.erase(flow);
        return;
    }
    if (flags & SYN) {
        if (flow != flows.end()) flows.erase(flow);
        Flow made;
        made.peer = who;
        made.port = port;
        made.got_to = at + 1;
        made.sent_to = uint32_t(++number) << 16;
        made.window = big(data, 14, 2);
        made.talk = accept(port);
        if (!made.talk) return segment(made, RST | ACK, 0, "");
        made.talk->who = who;
        segment(made, SYN | ACK, made.sent_to, "");
        flows.push_back(std::move(made));
        return;
    }
    if (flow == flows.end()) {
        Flow none;
        none.peer = who;
        none.port = port;
        none.got_to = at + uint32_t(inner.size());
        return segment(none, RST | ACK, confirmed, "");
    }
    flow->window = big(data, 14, 2);
    flow->idle = 0;
    if (flags & ACK) {
        uint32_t more = confirmed - flow->sent_to;
        if (!flow->open && more == 1) {
            flow->open = true;
            flow->sent_to = confirmed;
            flow->waited = flow->tries = 0;
        } else if (flow->open && more > 0 && more <= flow->under_way + (flow->end_sent && !flow->end_known)) {
            const size_t bytes = std::min<size_t>(more, flow->under_way);
            flow->talk->out.erase(0, bytes);
            flow->under_way -= bytes;
            flow->sent_to = confirmed;
            flow->waited = flow->tries = 0;
            flow->end_known |= more > bytes;
        }
    }
    const bool end = flags & FIN;
    if (inner.empty() && !end) {
        if (flow->end_known && flow->peer_ended) flows.erase(flow);
        return;
    }
    const uint32_t known = flow->got_to - at;
    const bool fits = known <= inner.size();
    if (fits) {
        inner.erase(0, known);
        flow->got_to += uint32_t(inner.size()) + (end && !flow->peer_ended);
        flow->peer_ended |= end;
        if (end) flow->talk->ends = true;
    }
    segment(*flow, ACK, flow->sent_to + uint32_t(flow->under_way) + (flow->end_sent && !flow->end_known), "");
    if (flow->end_known && flow->peer_ended) flows.erase(flow);
    else if (fits && !inner.empty()) flow->talk->got(inner);
}

/* Sends what there is, as far as the console has room for it. */
void Network::pump() {
    for (Flow &flow : flows) {
        if (!flow.open || flow.end_sent) continue;
        std::string &out = flow.talk->out;
        while (flow.under_way < out.size() && flow.under_way < flow.window) {
            const size_t size = std::min({SEGMENT, out.size() - flow.under_way, flow.window - flow.under_way});
            segment(flow, ACK | PSH, flow.sent_to + uint32_t(flow.under_way), out.substr(flow.under_way, size));
            flow.under_way += size;
        }
        if (flow.talk->ends && flow.under_way == out.size()) {
            segment(flow, ACK | FIN, flow.sent_to + uint32_t(out.size()), "");
            flow.end_sent = true;
        }
    }
}

void Network::tick() {
    for (auto flow = flows.begin(); flow != flows.end();) {
        const bool waits = !flow->open || flow->under_way || (flow->end_sent && !flow->end_known);
        bool gone = ++flow->idle > FORGOTTEN;
        if (!waits) flow->waited = 0;
        else if (++flow->waited > PATIENCE) {
            /* It got lost: once more. */
            flow->waited = 0;
            gone |= ++flow->tries > TRIES;
            flow->under_way = 0;
            flow->end_sent = false;
            if (!flow->open) segment(*flow, SYN | ACK, flow->sent_to, "");
        }
        flow = gone ? flows.erase(flow) : std::next(flow);
    }
    pump();
}
}
