#include "cfgread.hpp"
#include <cstdio>

static int readNumber(const char* path) {
    std::FILE* f = std::fopen(path, "r");
    if (f == nullptr) return -1;
    int v = -1;
    if (std::fscanf(f, "%d", &v) != 1) v = -1;
    std::fclose(f);
    return v;
}

static const int atLoad = readNumber("settings.cfg");     // when the library is loaded

int configValue() { return readNumber("settings.cfg"); }
int configAtLoad() { return atLoad; }
int tableValue() { return readNumber("tables/a.txt"); }
