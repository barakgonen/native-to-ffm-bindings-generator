#pragma once
// Only the parameters providerArrayParameters names are arrays (or those declared T a[N]): golden.sh gives
// --array-params "updateStore.oranges=CAP,*.stock=SHELF,fill.items=CAP,shop::total.values=3".
#define CAP 4
#define SHELF 2

struct Orange {
    int id;
    double weight;
};
struct Engine;                                          // only declared: a handle

extern "C" {
double updateStore(Orange* oranges, int n);             // named, with its function: an array of CAP oranges
double addOrange(const Orange* oranges);                // the same name, not named: ONE orange
double restock(Orange* oranges, int count);             // the same name, not named: ONE orange
double shelve(Orange* stock);                           // *.stock: an array in every function that has one
double unshelve(Orange* stock);
double lastFour(const Orange recent[CAP]);              // declared as an array by the header itself
}

namespace shop {
double fill(Orange* items);                             // named without its namespace (fill.items)
int total(const int* values);                           // named with it (shop::total.values)
int first(const int* values);                           // the same name, not named: a pointer, not an array
}

Orange mix(Orange a, Orange b);                         // by value: never arrays
int count(int n);                                       // not a pointer
int name(const char* label);                            // a string
int run(Engine* engine);                                // a handle
