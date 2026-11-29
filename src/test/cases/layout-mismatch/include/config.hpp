#pragma once
// A struct whose layout depends on a define: the C++ compiler gets -DCONFIG_V2 and jextract does not (golden.sh
// passes PROBE_FLAGS to the probe only), so the generation must stop with the difference, not write wrong offsets.

struct Config {
    int version;
#ifdef CONFIG_V2
    long long extra;
#endif
    int flags;
};

int apply(const Config& c);
