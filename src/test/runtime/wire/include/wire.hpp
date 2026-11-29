#pragma once
// A provider whose structs the C view must lay out exactly as the C++ compiler does (packed, alignas, a field that
// depends on a define), with a C enum it may extend, and a struct bigger than the API's scratch memory.
#include <cstdint>

enum Mode { MODE_OFF = 0, MODE_ON = 1 };         // a newer provider adds MODE_TURBO = 7

struct __attribute__((packed)) Header { char tag; std::int32_t length; };
struct alignas(16) Block { float values[3]; };
struct Setting { int id; Mode mode; };
struct Config {
    int version;
#ifdef WIRE_EXTRA
    long long extra;                              // the pom defines WIRE_EXTRA (providerDefines)
#endif
    int flags;
};
struct Frame { int n; double samples[8192]; };   // 64 KB: four times the scratch memory

// an object Java sees only through pointers (virtual functions): a handle
class Session {
public:
    explicit Session(int id) : id_(id) {}
    virtual ~Session() = default;
    virtual int id() const { return id_; }
private:
    int id_;
};
struct Job { int number; Session* session; };    // a struct with a handle field

int headerLength(const Header& h);
Header makeHeader(char tag, int length);
int blockMisalignment(const Block& b);           // the address of b modulo 16
float blockSum(const Block& b);
Setting newerSetting();                          // mode 7: not a constant of the Java enum
int modeOf(const Setting& s);
long long configExtra(const Config& c);
int configFlags(const Config& c);
double total(const Frame& f);

Session* openSession(int id);
int openSessionInto(int id, Session** out);       // 0, and *out set; -1 for a negative id (*out untouched)
int sessionId(const Session& s);
void closeSession(Session* s);
Job makeJob(int number, Session* s);
int jobSessionId(const Job& j);                   // -1 without a session
void stats(int* count, double* mean);             // either may be NULL: that output is skipped
int failWithErrno(int code);                      // sets errno to code and returns -1

// callbacks: a typedef'd one with a struct, an enum and a string; one declared in place, called from another
// thread; one the provider keeps (a listener)
typedef int (*Visitor)(const Header& h, Mode mode, const char* label, void* user);
int visitAll(int n, Visitor visitor, void* user);  // the sum of what the visitor returns
void countOnThread(int n, void (*cb)(int i));       // calls cb(0..n-1) from a thread of its own, then joins it
void registerListener(void (*listener)(int event));
void fireEvent(int event);                          // calls the listener, if there is one
void unregisterListener();

// pointer fields: read lazily, written back as the same address, pointing where the caller chooses
struct Anchor { double x; double y; };
struct Track { int id; Anchor* anchor; };
Track garbageTrack();                               // anchor is not a valid address: reading must not follow it
Track providerTrack();                              // anchor points to the provider's own Anchor
int anchoredToProvider(const Track& t);             // 1 if t.anchor is the provider's own Anchor
double providerAnchorSum();                         // x + y of the provider's own Anchor
void storeTrack(const Track& t);                    // keeps a copy of t (its anchor pointer, not the Anchor)
double storedAnchorSum();                           // x + y of what the kept Track's anchor points to
