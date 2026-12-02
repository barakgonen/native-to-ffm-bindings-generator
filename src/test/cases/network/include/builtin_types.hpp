#pragma once
// C++ built-in types and what C has for them: wchar_t (<stddef.h>), char16_t and char32_t (<uchar.h>'s typedefs);
// long double and __int128 (no Java type: their structs are opaque, a function with one is skipped).
struct WideText { wchar_t letter; char16_t unit; char32_t point; };
struct Precise { long double value; int digits; };
struct Huge { __int128 value; };

int wideLength(const WideText& text);
int digitsOf(const Precise* precise);
long double half(long double x);
