#!/bin/sh
# Builds a stand-in for the provider's libraries into lib/, the way vendors ship them: versioned SONAMEs, symbolic
# links, and no rpath (on their own, they find each other only through LD_LIBRARY_PATH).
#   lib/libtelemetry.so                 the provider library        NEEDED libtelemetry_math.so.1
#   lib/libtelemetry_math.so.1.4.0      SONAME libtelemetry_math.so.1, NEEDED libtelemetry_base.so.2
#   lib/libtelemetry_math.so.1 -> libtelemetry_math.so.1.4.0, lib/libtelemetry_math.so -> libtelemetry_math.so.1
#   lib/libtelemetry_base.so.2          SONAME libtelemetry_base.so.2
set -e
cd "$(dirname "$0")"
rm -rf lib && mkdir lib
CXX=${CXX:-c++}
$CXX -std=c++17 -O2 -fPIC -shared -Wl,-soname,libtelemetry_base.so.2 -o lib/libtelemetry_base.so.2 provider-src/base.cpp
$CXX -std=c++17 -O2 -fPIC -shared -Wl,-soname,libtelemetry_math.so.1 -o lib/libtelemetry_math.so.1.4.0 \
    provider-src/math.cpp -Llib -l:libtelemetry_base.so.2
ln -s libtelemetry_math.so.1.4.0 lib/libtelemetry_math.so.1
ln -s libtelemetry_math.so.1 lib/libtelemetry_math.so
$CXX -std=c++17 -O2 -fPIC -shared -Iinclude -o lib/libtelemetry.so provider-src/telemetry.cpp \
    -Llib -ltelemetry_math -Wl,-rpath-link,lib
echo "built lib/: $(ls lib | tr '\n' ' ')"
