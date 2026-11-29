#!/bin/bash
# Runtime tests of generated bindings in the situations an application meets beyond one jar on one class path:
#
#   two vendors     two bindings jars on one class path: their safe wrappers export the same function names, and
#                   each API must call its own library
#   two versions    two versions of one vendor's bindings in two class loaders of one JVM (a redeploy): the
#                   second must fail with the reason, not call the first one's library
#   one jar twice   the same jar in two class loaders: both work, and neither deletes the other's extraction
#   wire            structs the C view must lay out as C++ does (packed, alignas, a field behind a define given in
#                   providerDefines), a C enum value the Java enum does not know, a struct argument four times
#                   the scratch memory (platform and virtual threads, memory flat), handles of an opaque class (in,
#                   out, in a struct field), optional outputs (Ref.none() passes NULL; null is rejected), errno,
#                   callbacks (Java types in and out, from a provider thread, kept by the provider, exceptions),
#                   pointer fields (an invalid one read without a crash, the provider's own kept by address, one in
#                   the caller's arena, read and written through)
#   layout check    the same define given to the C++ compiler only (safeWrapperCompilerOptions): the goal stops
#   gamma           a provider shipped as libgamma.so.1 only (no libgamma.so), with its own copy of libstdc++
#                   (not bundled: the system's is used), regenerated with -Dnative-to-ffm.force=true, with a
#                   hand-written file in the generated folder (kept)
#
#   src/test/runtime.sh
#
# Needs what samples.sh needs: the plugin in the local Maven repository, Maven (MVN, MVN_OPTS), a JDK 25 (JAVA),
# jextract (JEXTRACT) and c++. Works in target/runtime-test.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
PLUGIN=$(cd "$HERE/../.." && pwd)
MVN=${MVN:-mvn}
MVN_OPTS=${MVN_OPTS:-}
JAVA=${JAVA:-java}
case $JAVA in */*) JAVAC=${JAVA%/*}/javac; JAR=${JAVA%/*}/jar ;; *) JAVAC=javac; JAR=jar ;; esac
JEXTRACT=${JEXTRACT:-jextract}
VERSION=$(sed -n 's|^    <version>\(.*\)</version>|\1|p' "$PLUGIN/pom.xml" | head -1)
JDK_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v "$JAVA")")")")
OUT=$PLUGIN/target/runtime-test
rm -rf "$OUT" && mkdir -p "$OUT"
fail=0

expect() {  # file, text: the file must contain the text
  grep -qF -- "$2" "$1" || { echo "runtime: $(basename "$(dirname "$1")"): no '$2' in $(basename "$1")"; fail=1; }
}
refute() {  # file, text: the file must not contain the text
  ! grep -qF -- "$2" "$1" || { echo "runtime: $(basename "$(dirname "$1")"): '$2' in $(basename "$1")"; fail=1; }
}

# a bindings project for provider $1 (sdk/include, sdk/lib), with more plugin configuration in $2
pom() {
  cat > "$OUT/$1/pom.xml" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <groupId>com.vendor$1</groupId>
    <artifactId>$1-bindings</artifactId>
    <version>1.0.0</version>
    <build>
        <plugins>
            <plugin>
                <groupId>io.nativeffm</groupId>
                <artifactId>native-to-ffm-bindings-generator</artifactId>
                <version>$VERSION</version>
                <configuration>
                    <providerDir>\${project.basedir}/sdk</providerDir>
                    ${2:-}
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
POM
}

# the goal in project $1 (more Maven arguments after it), then its jar: $OUT/$1.jar. Returns 1 if the goal fails.
bindings() {
  local d=$OUT/$1; shift
  (cd "$d" && JAVA_HOME=$JDK_HOME "$MVN" -B $MVN_OPTS -Djextract.executable="$JEXTRACT" "$@" \
      io.nativeffm:native-to-ffm-bindings-generator:$VERSION:generate) > "$d/mvn.log" 2>&1 || return 1
  rm -rf "$d/classes" && mkdir -p "$d/classes" && cp -r "$d/target/generated-resources/native-to-ffm/." "$d/classes/"
  "$JAVAC" -proc:none -d "$d/classes" $(find "$d/target/generated-sources" -name '*.java') 2>&1 | grep -v '^Picked up'
  "$JAR" --create --file "$OUT/$(basename "$d").jar" -C "$d/classes" .
}

# a small vendor SDK: name, version (what version() returns), library file name, so name
vendor() {
  local n=$1 v=$2 file=${3:-lib$1.so} soname=${4:-lib$1.so} d=$OUT/$1
  mkdir -p "$d/sdk/include" "$d/sdk/lib"
  cat > "$d/sdk/include/$n.hpp" <<H
#pragma once
struct Point { double x; double y; };
int version();
void check(int x);          // throws std::invalid_argument for x < 0
double norm(const Point& p);
H
  cat > "$d/sdk/$n.cpp" <<C
#include "$n.hpp"
#include <stdexcept>
#include <string>
int version() { return $v; }
void check(int x) { if (x < 0) throw std::invalid_argument("$n rejects " + std::to_string(x)); }
double norm(const Point& p) { return p.x + p.y; }
C
  c++ -std=c++17 -fPIC -shared -Wl,-soname,"$soname" -I "$d/sdk/include" -o "$d/sdk/lib/$file" "$d/sdk/$n.cpp"
}

run_java() {  # log file, class path, main class and arguments...
  local log=$1 cp=$2; shift 2
  (cd "$OUT" && env -u LD_LIBRARY_PATH "$JAVA" --enable-native-access=ALL-UNNAMED -Dnative-to-ffm.extract.dir="$OUT/extract" \
      -cp "$cp" "$@" > "$log" 2>&1)
}

mkdir -p "$OUT/extract" "$OUT/app-classes" "$OUT/apps"

# --- two vendors on one class path -----------------------------------------------------------------------------
vendor alpha 1 && pom alpha && bindings alpha || { echo "runtime: alpha: the goal failed"; tail -20 "$OUT/alpha/mvn.log"; exit 1; }
vendor beta 2 && pom beta && bindings beta || { echo "runtime: beta: the goal failed"; tail -20 "$OUT/beta/mvn.log"; exit 1; }
"$JAVAC" -proc:none -cp "$OUT/alpha.jar:$OUT/beta.jar" -d "$OUT/apps" "$HERE/runtime/app/Both.java" 2>&1 | grep -v '^Picked up'
for first in alpha beta; do
  log=$OUT/apps/both-$first.log
  run_java "$log" "apps:alpha.jar:beta.jar" Both $first
  expect "$log" "alpha version: 1"
  expect "$log" "beta version: 2"
  grep -q "alpha check: .*alpha rejects -1" "$log" || { echo "runtime: two vendors ($first first): alpha's error is not alpha's:"; cat "$log"; fail=1; }
  grep -q "beta check: .*beta rejects -2" "$log" || { echo "runtime: two vendors ($first first): beta's error is not beta's:"; cat "$log"; fail=1; }
done

# --- two versions of one vendor in two class loaders; one jar in two class loaders ------------------------------
mv "$OUT/alpha.jar" "$OUT/alpha-v1.jar"
(mkdir -p "$OUT/v3" && cd "$OUT/v3" && OUT=$OUT/v3 vendor alpha 3 && OUT=$OUT/v3 pom alpha && OUT=$OUT/v3 bindings alpha) \
  || { echo "runtime: alpha 3: the goal failed"; tail -20 "$OUT/v3/alpha/mvn.log"; exit 1; }
mv "$OUT/v3/alpha.jar" "$OUT/alpha-v3.jar"
"$JAVAC" -proc:none -cp "$OUT/alpha-v1.jar" -d "$OUT/app-classes" "$HERE/runtime/app/Probe.java" 2>&1 | grep -v '^Picked up'
"$JAVAC" -proc:none -d "$OUT/apps" "$HERE/runtime/app/TwoLoaders.java" 2>&1 | grep -v '^Picked up'
log=$OUT/apps/two-versions.log
run_java "$log" apps TwoLoaders alpha-v1.jar alpha-v3.jar
expect "$log" "application 1 (alpha-v1.jar): version 1"
expect "$log" "application 2 (alpha-v3.jar): UnsatisfiedLinkError: libalpha.so is loaded in this process already"
expect "$log" "One version of a native library per process"
expect "$log" "application 1 again: version 1"
log=$OUT/apps/one-jar-twice.log
run_java "$log" apps TwoLoaders alpha-v1.jar alpha-v1.jar
expect "$log" "application 1 (alpha-v1.jar): version 1"
expect "$log" "application 2 (alpha-v1.jar): version 1"
expect "$log" "application 1 again: version 1"
expect "$log" "application 2 again: version 1"
[ -z "$(ls -A "$OUT/extract")" ] || { echo "runtime: the extraction folders are not deleted at exit: $(ls "$OUT/extract")"; fail=1; }

# --- wire: layouts, enums, big arguments ---------------------------------------------------------------------------
w=$OUT/wire
mkdir -p "$w/sdk/lib" && cp -r "$HERE/runtime/wire/include" "$w/sdk/"
c++ -std=c++17 -fPIC -shared -pthread -DWIRE_EXTRA -I "$w/sdk/include" -o "$w/sdk/lib/libwire.so" "$HERE/runtime/wire/src/wire.cpp"
pom wire "<providerDefines><providerDefine>WIRE_EXTRA</providerDefine></providerDefines>"
bindings wire || { echo "runtime: wire: the goal failed"; grep "ERROR" "$w/mvn.log" | head -10; exit 1; }
expect "$w/mvn.log" "struct layouts match the C++ compiler's"
"$JAVAC" -proc:none -cp "$OUT/wire.jar" -d "$OUT/apps" "$HERE/runtime/app/Wire.java" 2>&1 | grep -v '^Picked up'
log=$OUT/apps/wire.log
run_java "$log" "apps:wire.jar" Wire
expect "$log" "packed in: 1234"
expect "$log" "packed out: x 77"
expect "$log" "aligned: 0 misaligned of 64, Block alignment 16"
expect "$log" "unknown enum: null 7 Setting[id=1, mode=7]"
expect "$log" "round trip: 7 7 9"
expect "$log" "define: 1099511627776 5"
expect "$log" "handles: 7 0 8 -1 true true 7 -1 true true"
expect "$log" "null reference: s"
expect "$log" "optional outputs: 3 2.5 null rejected"
expect "$log" "errno: -1 34 0"
expect "$log" "callback: 30 v0MODE_OFFfirst v1MODE_ONnext v2MODE_OFFnext"
expect "$log" "callback exception: visitor gave up after 2 calls"
expect "$log" "other thread: 4950 true"
expect "$log" "listener: [1, 2] uncaught [negative event -1]"
expect "$log" "callback calls: done"
expect "$log" "garbage pointer: 9 0xdead0"
expect "$log" "identity: 1 1 1.5 true"
expect "$log" "write through: 18.0"
expect "$log" "caller memory: 3.0 true"
expect "$log" "big argument: 4096.0 4096.0 memory flat"
grep -q "Exception\|Error" "$log" && { echo "runtime: wire:"; cat "$log"; fail=1; }

# the same define for the C++ compiler only: the C view (jextract) does not see the field, the goal stops
pom wire "<safeWrapperCompilerOptions><option>-DWIRE_EXTRA</option></safeWrapperCompilerOptions>"
if bindings wire; then
  echo "runtime: layout check: a define the C++ compiler alone gets did not stop the goal"; fail=1
else
  expect "$w/mvn.log" "the C views lay out 1 struct differently from the C++ compiler"
  expect "$w/mvn.log" "struct Config: sizeof is 24 in C++, 8 in the C view"
fi

# --- gamma: versioned file only, a shipped libstdc++, force, a hand-written file ----------------------------------
vendor gamma 5 libgamma.so.1 libgamma.so.1
libstdcxx=$(c++ -print-file-name=libstdc++.so.6)
cp "$(readlink -f "$libstdcxx")" "$OUT/gamma/sdk/lib/libstdc++.so.6"
pom gamma
bindings gamma || { echo "runtime: gamma: the goal failed"; grep "ERROR" "$OUT/gamma/mvn.log" | head -10; exit 1; }
g=$OUT/gamma
expect "$g/mvn.log" "provider library: $g/sdk/lib/libgamma.so.1"
expect "$g/mvn.log" "the provider ships libstdc++.so.6 in its folder: it is not bundled"
index=$(find "$g/target/generated-resources" -name libraries.txt)
! grep -v '^#' "$index" | grep -q 'libstdc++' && [ ! -e "$(dirname "$index")/libstdc++.so.6" ] \
  || { echo "runtime: gamma: the provider's libstdc++ is bundled"; fail=1; }
expect "$index" "libgamma.so.1"
api=$g/target/generated-sources/ffm-api/com/vendorgamma/gamma/api
echo "// notes of the application's developer" > "$api/Notes.java"
bindings gamma -Dnative-to-ffm.force=true || { echo "runtime: gamma (force): the goal failed"; grep "ERROR" "$g/mvn.log" | head; fail=1; }
refute "$g/mvn.log" "is up to date"
expect "$g/mvn.log" "kept 1 file(s) the generator did not write"
[ -f "$api/Notes.java" ] || { echo "runtime: gamma: the hand-written Notes.java was deleted"; fail=1; }
rm -f "$api/Notes.java"
bindings gamma || fail=1
expect "$g/mvn.log" "up to date"
cat > "$OUT/apps/Gamma.java" <<'J'
public class Gamma {
    public static void main(String[] a) {
        System.out.println("gamma version: " + com.vendorgamma.gamma.api.GammaApi.version());
    }
}
J
"$JAVAC" -proc:none -cp "$OUT/gamma.jar" -d "$OUT/apps" "$OUT/apps/Gamma.java" 2>&1 | grep -v '^Picked up'
run_java "$OUT/apps/gamma.log" "apps:gamma.jar" Gamma
expect "$OUT/apps/gamma.log" "gamma version: 5"

[ $fail = 0 ] && echo "runtime: two vendors, two versions, one jar twice, wire, layout check and gamma as expected"
exit $fail
