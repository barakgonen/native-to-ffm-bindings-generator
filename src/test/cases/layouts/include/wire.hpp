#pragma once
// Layouts the C view must keep exactly as the C++ compiler lays them out: the build compares the two.
#include <cstdint>

namespace wire {

// packed, written three ways
struct __attribute__((packed)) Header { char tag; std::int32_t length; };
struct Trailer { char tag; std::int32_t crc; } __attribute__((packed));
struct [[gnu::packed]] Marker { char tag; double at; };

// a larger alignment for the whole struct, as alignas and as a GNU attribute
struct alignas(16) Block { float values[3]; };
struct __attribute__((aligned(8))) Slot { char id; };
struct alignas(double) Cell { char id; };

// a larger alignment for one member
struct Sample { char channel; alignas(8) std::int32_t value; };

// #pragma pack (kept as it is in the C view)
#pragma pack(push, 1)
struct Packed1 { char a; std::int16_t b; std::int32_t c; };
#pragma pack(pop)

// bit-fields: Java could not read or write them, so the struct is opaque
struct Flags { unsigned ready : 1; unsigned error : 1; unsigned : 0; unsigned level : 4; };

struct Frame { Header header; Block block; Trailer trailer; };

int send(const Header& h, const Trailer& t, const Marker& m);
int store(const Block& b, const Slot& s, const Cell& c, const Sample& x, const Packed1& p);
Frame frame(int n);
Flags* flags();
unsigned ready(const Flags* f);

}  // namespace wire
