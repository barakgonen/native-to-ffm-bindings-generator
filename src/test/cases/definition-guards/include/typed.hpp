#pragma once
// Definitions under their own guards, as MATLAB Coder and other generators write them (#ifndef X, #define X): true
// where the header declares them, so the safe wrapper and the layout probe, which come after the #include, must not
// repeat them as conditions. An ordinary #ifdef stays one.

#ifndef struct_tag_Sample
#define struct_tag_Sample
struct tag_Sample {
    int id;
    double value;
};
#endif

#ifndef typedef_Sample
#define typedef_Sample
typedef struct tag_Sample Sample;
#endif

#if !defined(typedef_Window)
#define typedef_Window
typedef struct {
    double from;
    double to;
} Window;
#endif

#ifndef SAMPLE_API_DECLARED
#define SAMPLE_API_DECLARED
double sampleSpan(const Sample* sample, const Window* window);
#endif

#ifdef WITH_EXTRA       // not given: neither C++ nor the C view has it
struct Extra {
    int x;
};
void extra(Extra* e);
#endif
