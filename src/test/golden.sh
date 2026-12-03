#!/bin/bash
# Golden test of the generators: runs CppToC -> jextract -> RecordGen on every case below and compares what they
# write (C views, safe wrapper files, the model, the Java classes, their console output) with expected/<case>/,
# and compiles the Java classes with jextract's (a case whose Java does not compile gets a javac.log).
#
#   src/test/golden.sh            compare (exit 1 and the list of differing files if anything changed)
#   src/test/golden.sh --update   accept the current output as expected (review the diff in git first)
#
# Needs a JDK 25 (JAVA, default: java on the PATH), jextract (JEXTRACT, default: jextract on the PATH) and a C++
# compiler for the layout probes (CXX, default: c++; a case whose probe does not compile gets a probe.log). The
# generators run from the command line here, with the options the Maven goal passes them.
# The expected Java depends on the platform's C type sizes: it was generated on Linux x86-64.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
. "$HERE/generators.sh"
OUT=$PLUGIN/target/golden
JEXTRACT=${JEXTRACT:-jextract}
CXX=${CXX:-c++}
rm -rf "$OUT" && mkdir -p "$OUT"

# The console output, without what depends on the machine: JVM notes and absolute paths.
log() { grep -v "^Picked up " | sed "s#$OUT#<out>#g; s#$PLUGIN#<project>#g; s#/tmp/recordgen[0-9]*#<tmp>#g; s#/\.recordgen[0-9]*/#/<tmp>/#g"; }

# MODULE=<name>, FILES=<names>, LIBRARIES=<files>, AUTO_LOAD=false before a case: RecordGen's --module, --files,
# --libraries, --auto-load; PROBE_FLAGS=<options>: more options for the layout probe's compiler only. Then: case name, safe wrapper base name, --array-params, CppToC's header options...
case_() {
  local c=$1 name=$2 arrays=$3; shift 3
  local w=$OUT/$c
  mkdir -p "$w"
  "$JAVA" -cp "$GENERATORS" io.nativeffm.cpptoc.CppToC --out "$w/c" --name "$name" --array-params="$arrays" "$@" 2>&1 | log > "$w/cpptoc.log"
  [ -f "$w/c/include/${name}_safe.h" ] || return 0
  # the layout probe, as BuildSafeLib runs it: the C++ compiler's struct layouts, which RecordGen compares
  local inc=() a prev=
  for a in "$@"; do [ "$prev" = --include-dir ] && inc+=(-I "$a"); prev=$a; done
  if "$CXX" -std=c++17 -w ${PROBE_FLAGS:-} "${inc[@]}" -o "$w/probe" "$w/c/src/${name}_layouts.cpp" > /dev/null 2>&1; then
    "$w/probe" > "$w/layouts.txt"
    rm -f "$w/probe"
  else
    echo "the layout probe does not compile: the headers cannot be included together" > "$w/probe.log"
  fi
  "$JEXTRACT" --output "$w/jextract" --target-package gen.ffi \
      -I "$w/c/include" "$w/c/include/${name}_safe.h" > /dev/null 2>&1
  "$JAVA" --enable-native-access=ALL-UNNAMED -cp "$GENERATORS" io.nativeffm.recordgen.RecordGen --model "$w/c/${name}_model.json" \
      --jextract "$w/jextract" --jextract-package gen.ffi --package gen --out "$w/java" --libraries "${LIBRARIES:-lib$name.so,lib${name}_safe.so}" \
      --library-dir-variable "$(echo "$name" | tr a-z A-Z)_LIBRARY_DIR" ${MODULE:+--module "$MODULE"} \
      $([ -f "$w/layouts.txt" ] && echo --layouts "$w/layouts.txt") ${FILES:+--files "$FILES"} ${AUTO_LOAD:+--auto-load "$AUTO_LOAD"} \
      2>&1 | log > "$w/recordgen.log"
  # the generated Java must compile, with jextract's: a javac.log in the output means it does not
  "$JAVAC" -proc:none -d "$w.classes" $(find "$w/java" "$w/jextract" -name '*.java' 2>/dev/null) > "$w/javac.log" 2>&1 || true
  grep -v '^Picked up ' "$w/javac.log" | log > "$w/javac.log.tmp"; mv "$w/javac.log.tmp" "$w/javac.log"
  [ -s "$w/javac.log" ] || rm -f "$w/javac.log"
  rm -rf "$w/jextract" "$w.classes"                        # jextract's own output is not ours to check
  if [ "$c" != device-registry ]; then                     # the runtime classes are the same in every case
    rm -rf "$w/java/gen/runtime"
    rm -f "$w/java/gen/internal/RecordSupport.java"
  fi
}

SAMPLES=$HERE/samples
CASES=$HERE/cases
AP=cameras=REGISTRY_CAPACITY,lidars=REGISTRY_CAPACITY,radars=REGISTRY_CAPACITY
MODULE=gen.devices FILES=registry.cfg,calibration/lidar.csv \
LIBRARIES=libdevcore.so.1,libdevice_registry.so,libdevice_registry_safe.so \
case_ device-registry  device_registry "$AP" --include-dir "$CASES/device-registry/include" --headers=device_registry_types.hpp,device_registry.hpp=RegistryApi
case_ multi-header-all device_registry ""    --include-dir "$SAMPLES/multi-header/include" --exclude='internal/**'
case_ multi-header-two inventory   ""    --include-dir "$SAMPLES/multi-header/include" --headers inventory.hpp,pricing/pricing.hpp=PricingApi
case_ matlab           sensor      ""    --include-dir "$SAMPLES/matlab/include" --headers=sensor_types.h,sensor.h=SensorApi,sensor_initialize.h=SensorApi,sensor_terminate.h=SensorApi
case_ cpp-features     nasty       "values,*.items" --include-dir "$CASES/cpp-features/include" --headers nasty.hpp
case_ include-guards   guard       ""    --include-dir "$CASES/include-guards/include"
case_ definition-guards typed      ""    --include-dir "$CASES/definition-guards/include"
case_ many-fields      big         ""    --include-dir "$CASES/many-fields/include"
case_ c-enums          e           ""    --include-dir "$CASES/c-enums/include"
case_ layouts          wire        ""    --include-dir "$CASES/layouts/include"
case_ network          net         ""    --include-dir "$CASES/network/include"
case_ values           values      ""    --include-dir "$CASES/values/include"
PROBE_FLAGS=-DCONFIG_V2 \
case_ layout-mismatch  config      ""    --include-dir "$CASES/layout-mismatch/include"
AUTO_LOAD=false \
case_ array-params     a           "camera=REGISTRY_CAPACITY,registry_init.cameras" --include-dir "$CASES/array-params/include"
case_ array-params-exact shop     "updateStore.oranges=CAP,*.stock=SHELF,fill.items=CAP,shop::total.values=3" \
      --include-dir "$CASES/array-params-exact/include"
# entries that would make a parameter an array it is not, or name nothing: each stops CppToC, with what to do
for spec in "oranges=CAP" "n=3" "a=2" "mix.a=2" "count.n=3" "label=8" "engine=2" "itme=2" "typo.itme=2" "nofn.x=2" \
            "values=3" "oranges=4x" "bad name=1"; do
  printf '%s\n  ' "$spec"
  "$JAVA" -cp "$GENERATORS" io.nativeffm.cpptoc.CppToC --out "$OUT/array-params-errors.tmp" --name shop --array-params="$spec" \
      --include-dir "$CASES/array-params-exact/include" 2>&1 | log | grep -- "--array-params" || echo "(accepted)"
done > "$OUT/array-params-exact/errors.txt"
rm -rf "$OUT/array-params-errors.tmp"
case_ exceptions       store       ""    --include-dir "$CASES/exceptions/include" --headers store.hpp \
      --exceptions='vendor::Timeout=message(),vendor::Error=message(),vendor::Fault=code' --exception-headers=errors.hpp
case_ missing-header   x           ""    --include-dir "$CASES/device-registry/include" --headers nope.h
case_ unknown-option   x           ""    --include-dir "$CASES/device-registry/include" --frobnicate

# what the goal says when the safe wrapper does not compile, for every kind of compiler output
mkdir -p "$OUT/messages" "$OUT/messages.classes"
"$JAVAC" -proc:none -cp "$GENERATORS" -d "$OUT/messages.classes" "$HERE/messages/io/nativeffm/cpptoc/CompileFailures.java" 2>&1 | grep -v '^Picked up'
env -u TMPDIR "$JAVA" -cp "$GENERATORS:$OUT/messages.classes" io.nativeffm.cpptoc.CompileFailures 2>&1 | log > "$OUT/messages/compile-failures.txt"
rm -rf "$OUT/messages.classes"

if [ "${1:-}" = "--update" ]; then
  rm -rf "$HERE/expected" && cp -r "$OUT" "$HERE/expected"
  echo "golden: expected/ updated ($(find "$HERE/expected" -type f | wc -l) files)"
  exit 0
fi
if diff -r -q "$HERE/expected" "$OUT" > "$OUT.diff"; then
  echo "golden: identical ($(find "$OUT" -type f | wc -l) files)"
else
  sed "s#$HERE/expected#expected#g; s#$OUT#<out>#g" "$OUT.diff"
  echo "golden: differences (diff -r $HERE/expected $OUT)"
  exit 1
fi
