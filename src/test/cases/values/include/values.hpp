#pragma once
// Values built in Java must be the values C's bytes read as: what the builder is not given is zero, as in C
// (lists filled to C's size, nested structs and enums of zeros, NULL pointers), so a value equals itself read back.

enum Mode { MODE_OFF, MODE_ON };
enum Level { LEVEL_LOW = 1, LEVEL_HIGH = 2 };   // no constant for 0

struct Cell {
    int x;
    int y;
};

struct Grid {
    int cells[2][3];        // a list of lists
    char names[3][8];       // a list of strings
    Cell corners[2];        // a list of structs
    Cell origin;            // a struct
    Mode mode;              // an enum with a constant for 0
    Level level;            // an enum without one
    double* samples;        // a raw pointer
    Cell* next;             // a typed pointer
    Mode modes[2];          // a list of enums
};

struct Odd {
    double EMPTY;           // a field named EMPTY: empty in Java, next to the empty() method
    int values[3];
};

extern "C" int gridSum(const Grid* grid);
extern "C" void gridFill(Grid* grid);
extern "C" double oddSum(const Odd* odd);
