// The provider of src/test/cases/array-params-exact: each function reads as many elements as its declaration
// promises, so a parameter generated as an array where C reads one (or the reverse) shows in the sums.
#include "shop.hpp"
#include <cstring>

struct Engine { int speed; };

static double sum(const Orange* o, int n) {
    double s = 0;
    for (int i = 0; i < n; i++) s += o[i].id * 1000 + o[i].weight;
    return s;
}

extern "C" double updateStore(Orange* oranges, int n) {
    for (int i = 0; i < CAP; i++) oranges[i].weight += n;    // writes back into Java's array
    return sum(oranges, CAP);
}
extern "C" double addOrange(const Orange* oranges) { return sum(oranges, 1); }
extern "C" double restock(Orange* oranges, int count) {
    oranges->weight += count;                                // one orange, given back
    return sum(oranges, 1);
}
extern "C" double shelve(Orange* stock) { return sum(stock, SHELF); }
extern "C" double unshelve(Orange* stock) { return -sum(stock, SHELF); }
extern "C" double lastFour(const Orange recent[CAP]) { return sum(recent, CAP); }

namespace shop {
double fill(Orange* items) {
    for (int i = 0; i < CAP; i++) items[i] = Orange{i + 1, 0.5 * i};
    return sum(items, CAP);
}
int total(const int* values) { return values[0] + values[1] + values[2]; }
int first(const int* values) { return values[0]; }
}

Orange mix(Orange a, Orange b) { return Orange{a.id + b.id, a.weight + b.weight}; }
int count(int n) { return n * 2; }
int name(const char* label) { return static_cast<int>(std::strlen(label)); }
int run(Engine* engine) { return engine == nullptr ? -1 : engine->speed; }
