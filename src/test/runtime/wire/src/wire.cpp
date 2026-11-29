#include "wire.hpp"
#include <cerrno>
#include <cstdint>
#include <thread>

int headerLength(const Header& h) { return h.tag == 'h' ? h.length : -1; }
Header makeHeader(char tag, int length) { Header h; h.tag = tag; h.length = length; return h; }
int blockMisalignment(const Block& b) { return static_cast<int>(reinterpret_cast<std::uintptr_t>(&b) % 16); }
float blockSum(const Block& b) { return b.values[0] + b.values[1] + b.values[2]; }
Setting newerSetting() { Setting s; s.id = 1; s.mode = static_cast<Mode>(7); return s; }
int modeOf(const Setting& s) { return static_cast<int>(s.mode); }
long long configExtra(const Config& c) { return c.extra; }
int configFlags(const Config& c) { return c.flags; }
Session* openSession(int id) { return new Session(id); }
int openSessionInto(int id, Session** out) {
    if (id < 0) return -1;
    *out = new Session(id);
    return 0;
}
int sessionId(const Session& s) { return s.id(); }
void closeSession(Session* s) { delete s; }
Job makeJob(int number, Session* s) { Job j; j.number = number; j.session = s; return j; }
int jobSessionId(const Job& j) { return j.session != nullptr ? j.session->id() : -1; }
void stats(int* count, double* mean) {
    if (count != nullptr) *count = 3;
    if (mean != nullptr) *mean = 2.5;
}
int failWithErrno(int code) { errno = code; return -1; }

int visitAll(int n, Visitor visitor, void* user) {
    int sum = 0;
    for (int i = 0; i < n; i++) {
        Header h;
        h.tag = 'v';
        h.length = i;
        sum += visitor(h, i % 2 == 0 ? MODE_OFF : MODE_ON, i == 0 ? "first" : "next", user);
    }
    return sum;
}
void countOnThread(int n, void (*cb)(int i)) {
    std::thread t([=] { for (int i = 0; i < n; i++) cb(i); });
    t.join();
}
static void (*listener_)(int) = nullptr;
void registerListener(void (*listener)(int event)) { listener_ = listener; }
void fireEvent(int event) { if (listener_ != nullptr) listener_(event); }
void unregisterListener() { listener_ = nullptr; }

static Anchor provider_anchor_ = {1.5, 2.5};
static Track stored_ = {0, nullptr};
Track garbageTrack() { Track t; t.id = 9; t.anchor = reinterpret_cast<Anchor*>(static_cast<std::uintptr_t>(0xdead0)); return t; }
Track providerTrack() { Track t; t.id = 1; t.anchor = &provider_anchor_; return t; }
int anchoredToProvider(const Track& t) { return t.anchor == &provider_anchor_ ? 1 : 0; }
double providerAnchorSum() { return provider_anchor_.x + provider_anchor_.y; }
void storeTrack(const Track& t) { stored_ = t; }
double storedAnchorSum() { return stored_.anchor != nullptr ? stored_.anchor->x + stored_.anchor->y : -1; }

double total(const Frame& f) {
    double t = 0;
    for (int i = 0; i < f.n; i++) t += f.samples[i];
    return t;
}
