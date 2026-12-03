// The provider of src/test/cases/values: sums and fills every field at its C offset.
#include "values.hpp"

extern "C" int gridSum(const Grid* g) {
    int sum = 0;
    for (int i = 0; i < 2; i++)
        for (int k = 0; k < 3; k++) sum += g->cells[i][k] * (i * 3 + k + 1);
    for (int i = 0; i < 3; i++) sum += g->names[i][0] * 100 * (i + 1);
    sum += g->corners[1].x * 1000 + g->corners[1].y * 10000 + g->origin.x * 100000 + g->origin.y * 1000000;
    sum += g->mode * 10000000 + g->level * 20000000 + (g->samples != nullptr) * 3 + (g->next != nullptr) * 5;
    sum += g->modes[1] * 7;
    return sum;
}

extern "C" void gridFill(Grid* g) {
    for (int i = 0; i < 2; i++)
        for (int k = 0; k < 3; k++) g->cells[i][k] = i * 10 + k;
    for (int i = 0; i < 3; i++) {
        for (int k = 0; k < 8; k++) g->names[i][k] = 0;
        g->names[i][0] = static_cast<char>('a' + i);
        g->names[i][1] = static_cast<char>('A' + i);
    }
    g->corners[0] = Cell{1, 2};
    g->corners[1] = Cell{3, 4};
    g->origin = Cell{5, 6};
    g->mode = MODE_ON;
    g->level = LEVEL_HIGH;
    g->samples = nullptr;
    g->next = nullptr;
    g->modes[0] = MODE_ON;
    g->modes[1] = MODE_OFF;
}

extern "C" double oddSum(const Odd* o) { return o->EMPTY + o->values[0] + o->values[1] * 10 + o->values[2] * 100; }
