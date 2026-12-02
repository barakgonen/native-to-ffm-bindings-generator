// The provider of src/test/cases/network/include: it reads and writes every field at the offsets its compiler
// gives them (packed by an included #pragma pack, by attribute macros, the 32 KB UDPChannel).
#include "messages.h"
#include "builtin_types.hpp"

extern "C" double udpChecksum(const UDPChannel* c) {
    double sum = c->Main.Length + c->Main.Data[0] + c->Main.Data[249];
    for (int i = 0; i < 15; i++) sum += c->MH[i].Length * (i + 1) + c->MH[i].Data[i] + c->MH[i].Data[249];
    return sum;
}

extern "C" void udpFill(UDPChannel* c, int seed) {
    c->Main.Length = seed;
    for (int k = 0; k < 250; k++) c->Main.Data[k] = seed + k * 0.5;
    for (int i = 0; i < 15; i++) {
        c->MH[i].Length = seed + i;
        for (int k = 0; k < 250; k++) c->MH[i].Data[k] = 0;
        c->MH[i].Data[249] = i * 1000 + seed;
    }
}

extern "C" int packetCheck(const NetPacket* p) {
    return p->id * 1000 + p->samples[2].port + static_cast<int>(p->samples[1].value) + p->samples[0].kind;
}

extern "C" NetPacket makePacket(short id) {
    NetPacket p;
    p.id = id;
    for (int i = 0; i < 3; i++) {
        p.samples[i].kind = static_cast<char>('a' + i);
        p.samples[i].value = id + i * 0.25;
        p.samples[i].port = static_cast<unsigned short>(8000 + i);
    }
    return p;
}

extern "C" int frameCheck(const NetFrame* f, const NetLoose* loose, const NetCounter* counter, const NetField* field,
                          const NetBoth* both) {
    return f->header.length + f->packet.id + f->packet.samples[2].port + f->trailer.crc + f->channel.Length
           + static_cast<int>(f->channel.Data[249]) + static_cast<int>(loose->value) + counter->count + field->value
           + both->value;
}

int wideLength(const WideText& t) { return static_cast<int>(t.letter) + t.unit + static_cast<int>(t.point); }
int digitsOf(const Precise* p) { return p != nullptr ? p->digits : -1; }
long double half(long double x) { return x / 2; }
