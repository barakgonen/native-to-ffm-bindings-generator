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
#   net             network headers: a #pragma pack from an included header, attribute macros from another one,
#                   the 32 KB UDPChannel (typedef'd anonymous structs, an array of 15), wchar_t, char16_t, long double
#   values          what a builder is not given is what C's zero bytes read as (lists filled to C's size, structs,
#                   enums, pointers), so a value built in Java equals itself read back from C
#   fruit           the banana provider's fruit_store_types.hpp (Pizza 64 KB, SysTrack 252 fields, SALogger's
#                   pointers, SysTrAdd, UDPChannel) into C++ functions and back
#   broken          the first version of that header (a member declared twice): the goal names the error and says
#                   it is the header's
#   gamma           a provider shipped as libgamma.so.1 only (no libgamma.so), with its own copy of libstdc++
#                   (not bundled: the system's is used), regenerated with -Dnative-to-ffm.force=true, with a
#                   hand-written file in the generated folder (kept)
#   zeta            a provider library named like a JDK library (libnet.so): a build warning, and the reason at
#                   the first call
#   tmp             jextract without a usable temporary folder (missing; full, as a user's /tmp was): the goal
#                   says it is the machine, and what to do
#   files           a provider that reads its configuration from the working directory: the additional files copied
#                   there by AdditionalFiles.copyTo (before loading; KEEP, REPLACE, some, an unknown name), by
#                   CFGREAD_FILES_DIR (variable, property), from the folder CFGREAD_LIBRARY_DIR names
#   arrays          only the parameters providerArrayParameters names are arrays: one name in three functions,
#                   unqualified, and a typo stop the goal; named ones are arrays and the others single objects,
#                   each called with as many elements as C reads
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

# --- net: network headers (golden's network case): an included #pragma pack, attribute macros, the 32 KB
#     UDPChannel, wchar_t and char16_t fields, a struct with a long double (a handle) -----------------------------
n=$OUT/net
mkdir -p "$n/sdk/lib" && cp -r "$HERE/cases/network/include" "$n/sdk/"
c++ -std=c++17 -fPIC -shared -I "$n/sdk/include" -o "$n/sdk/lib/libnetmsg.so" "$HERE/runtime/net/src/net.cpp"   # not libnet.so: the JDK has one
pom net
bindings net || { echo "runtime: net: the goal failed"; grep "ERROR" "$n/mvn.log" | head -10; exit 1; }
expect "$n/mvn.log" "13 struct layouts match the C++ compiler's"
expect "$n/mvn.log" "half: not in jextract's output (it uses long double"
"$JAVAC" -proc:none -cp "$OUT/net.jar" -d "$OUT/apps" "$HERE/runtime/app/Net.java" 2>&1 | grep -v '^Picked up'
log=$OUT/apps/net.log
run_java "$log" "apps:net.jar" Net
expect "$log" "udp in: true 32128"
expect "$log" "udp out: 7 131.5 21 14007.0"
expect "$log" "packet out: 42 c 42.5 8002 35"
expect "$log" "packet in: 14023"
expect "$log" "frame in: 543219113 2056"
expect "$log" "wide: 128643 -1"
grep -q "Exception\|Error" "$log" && { echo "runtime: net:"; cat "$log"; fail=1; }

# --- values: what a builder is not given is zero, as C's bytes read (golden's values case) ------------------------
v=$OUT/values
mkdir -p "$v/sdk/lib" && cp -r "$HERE/cases/values/include" "$v/sdk/"
c++ -std=c++17 -fPIC -shared -I "$v/sdk/include" -o "$v/sdk/lib/libvalues.so" "$HERE/runtime/values/src/values.cpp"
pom values
bindings values || { echo "runtime: values: the goal failed"; grep "ERROR" "$v/mvn.log" | head -10; exit 1; }
"$JAVAC" -proc:none -cp "$OUT/values.jar" -d "$OUT/apps" "$HERE/runtime/app/Values.java" 2>&1 | grep -v '^Picked up'
log=$OUT/apps/values.log
run_java "$log" "apps:values.jar" Values
expect "$log" "empty: true true 0 [[0, 0, 0], [0, 0, 0]] [, , ] 2 Cell[x=0, y=0] MODE_OFF null 0 0 null [MODE_OFF, MODE_OFF]"
expect "$log" "part: 10012705 [[1, 2, 0], [0, 0, 0]] [ab, , ] [MODE_OFF, MODE_OFF]"
expect "$log" "filled: true true [aA, bB, cC]"
expect "$log" "round trip: true true true"
expect "$log" "odd: 1.5 [1, 0, 0] true 0.0"
expect "$log" "long: cells[] has 4 elements, the maximum is 3"
expect "$log" "setters: 10109747 [[1, 2, 0], [0, 0, 7]] [ab, , ] Cell[x=1, y=0]"
expect "$log" "fixed size: UnsupportedOperation IllegalArgument IllegalArgument NullPointer"
expect "$log" "null: Cell[x=0, y=0] MODE_OFF 0"
expect "$log" "independent: true 0 [[0, 0, 0], [0, 0, 0]] false"
expect "$log" "copy: 0 2 false true"
grep -q "Exception\|Error" "$log" && { echo "runtime: values:"; cat "$log"; fail=1; }

# --- fruit: the banana provider's fruit_store_types.hpp, into C++ and back ---------------------------------------
fr=$OUT/fruit
mkdir -p "$fr/sdk/lib" && cp -r "$HERE/runtime/fruit/include" "$fr/sdk/"
c++ -std=c++17 -fPIC -shared -I "$fr/sdk/include" -o "$fr/sdk/lib/libfruit.so" "$HERE/runtime/fruit/src/fruit.cpp"
pom fruit
bindings fruit || { echo "runtime: fruit: the goal failed"; grep "ERROR" "$fr/mvn.log" | head -10; exit 1; }
expect "$fr/mvn.log" "11 struct layouts match the C++ compiler's"
"$JAVAC" -proc:none -cp "$OUT/fruit.jar" -d "$OUT/apps" "$HERE/runtime/app/Fruit.java" 2>&1 | grep -v '^Picked up'
log=$OUT/apps/fruit.log
run_java "$log" "apps:fruit.jar" Fruit
expect "$log" "pizza in: 99122321.5 64072"
expect "$log" "pizza out: 2.0 4.0 24.0 8000.0 3999.5"
expect "$log" "sys track in: 971.5 7632"
expect "$log" "sys track out: 1 2 3 4 5.5 6 7 8.5 true"
expect "$log" "sys tr add in: 1404232.5 4560"
expect "$log" "logger in: 2028.0 32"
expect "$log" "udp in: 1439399.0 32128"
grep -q "Exception\|Error" "$log" && { echo "runtime: fruit:"; cat "$log"; fail=1; }

# --- broken: a provider header no C++ compiler accepts (a struct member declared twice): the goal says so --------
k=$OUT/broken
mkdir -p "$k/sdk/lib" && cp -r "$HERE/runtime/broken/include" "$k/sdk/"
c++ -std=c++17 -fPIC -shared -o "$k/sdk/lib/libbroken.so" -x c++ /dev/null
pom broken
if bindings broken; then
  echo "runtime: broken: the goal succeeded with a header that does not compile"; fail=1
else
  expect "$k/mvn.log" "the provider's header does not compile: fruit_store_types.hpp:99: redeclaration of 'int SysTrack::a11' (and 3 more errors, above)"
  expect "$k/mvn.log" "The error is in the provider's header, not in generated code"
  refute "$k/mvn.log" "the layout probe"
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

# --- zeta: a provider library named like one of the JDK's (libnet.so): a warning, then the reason ---------------
vendor zeta 6 libnet.so libnet.so
pom zeta
bindings zeta || { echo "runtime: zeta: the goal failed"; grep "ERROR" "$OUT/zeta/mvn.log" | head -10; exit 1; }
expect "$OUT/zeta/mvn.log" "libnet.so has the name of a library of the JDK"
cat > "$OUT/apps/Zeta.java" <<'J'
public class Zeta {
    public static void main(String[] a) {
        java.net.InetAddress.getLoopbackAddress();                 // the JDK loads its libnet.so
        try {
            System.out.println("zeta version: " + com.vendorzeta.net.api.ZetaApi.version());
        } catch (UnsatisfiedLinkError e) {
            System.out.println("zeta: " + e.getMessage());
        }
    }
}
J
"$JAVAC" -proc:none -cp "$OUT/zeta.jar" -d "$OUT/apps" "$OUT/apps/Zeta.java" 2>&1 | grep -v '^Picked up'
run_java "$OUT/apps/zeta.log" "apps:zeta.jar" Zeta
expect "$OUT/apps/zeta.log" "zeta: libnet.so has the name of a library of the JDK, which this JVM has loaded"
expect "$OUT/apps/zeta.log" "ask the provider for it under another name"

# --- tmp: jextract cannot write its temporary file (a full, missing or read-only java.io.tmpdir): the goal says so
cat > "$OUT/jextract-no-tmp" <<J
#!/bin/sh
JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$OUT/no-such-folder" exec "$JEXTRACT" "\$@"
J
cat > "$OUT/jextract-full-tmp" <<'J'
#!/bin/sh
echo 'fatal: Unexpected exception java.lang.RuntimeException: org.openjdk.jextract.clang.TranslationUnit$TranslationUnitSaveException: Cannot save translation unit to: /tmp/jextract$5203675624368905306.pch. Error: Unknown occurred'
exit 5
J
chmod +x "$OUT/jextract-no-tmp" "$OUT/jextract-full-tmp"
for jx in no-tmp full-tmp; do
  if (cd "$OUT/alpha" && JAVA_HOME=$JDK_HOME "$MVN" -B $MVN_OPTS -Djextract.executable="$OUT/jextract-$jx" \
        -Dnative-to-ffm.force=true io.nativeffm:native-to-ffm-bindings-generator:$VERSION:generate) > "$OUT/alpha/mvn-$jx.log" 2>&1; then
    echo "runtime: tmp ($jx): the goal succeeded"; fail=1
  fi
done
expect "$OUT/alpha/mvn-no-tmp.log" "jextract could not write its temporary file $OUT/no-such-folder/jextract"
expect "$OUT/alpha/mvn-no-tmp.log" "$OUT/no-such-folder does not exist. This is the machine, not the code: create $OUT/no-such-folder"
expect "$OUT/alpha/target/native-to-ffm-build.log" "[ERROR] native-to-ffm: FAILED: jextract could not write its temporary file /tmp/jextract"
expect "$OUT/alpha/target/native-to-ffm-build.log" "[INFO] fatal: Unexpected exception java.lang.RuntimeException"
# TMPDIR that is not a folder: the compiler uses /tmp, and the log says so
(cd "$OUT/alpha" && TMPDIR=$OUT/no-such-folder JAVA_HOME=$JDK_HOME "$MVN" -B $MVN_OPTS -Djextract.executable="$JEXTRACT" \
    -Dnative-to-ffm.force=true io.nativeffm:native-to-ffm-bindings-generator:$VERSION:generate) > "$OUT/alpha/mvn-tmpdir.log" 2>&1 \
  || { echo "runtime: tmp: the goal failed with TMPDIR not a folder"; grep ERROR "$OUT/alpha/mvn-tmpdir.log" | head -3; fail=1; }
expect "$OUT/alpha/mvn-tmpdir.log" "TMPDIR=$OUT/no-such-folder is not a folder: the C++ compiler writes its temporary files to /tmp instead"
expect "$OUT/alpha/mvn-full-tmp.log" "jextract could not write its temporary file /tmp/jextract\$5203675624368905306.pch: /tmp is full or not writable. This is the machine, not the code: free space in /tmp, or give jextract's JVM another temporary folder (JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/path/with/space mvn ...)"

# --- files: a provider that reads its configuration from the working directory: the additional files copied there
c=$OUT/cfgread
mkdir -p "$c/sdk/include" "$c/sdk/lib" "$c/files/tables"
cp "$HERE/runtime/cfgread/cfgread.hpp" "$c/sdk/include/"
c++ -std=c++17 -fPIC -shared -I "$c/sdk/include" -o "$c/sdk/lib/libcfgread.so" "$HERE/runtime/cfgread/cfgread.cpp"
echo 42 > "$c/files/settings.cfg"
echo 5 > "$c/files/tables/a.txt"
pom cfgread "<additionalFiles><additionalFile>\${project.basedir}/files/settings.cfg</additionalFile><additionalFile>\${project.basedir}/files/tables</additionalFile></additionalFiles>"
bindings cfgread || { echo "runtime: files: the goal failed"; grep "ERROR" "$c/mvn.log" | head -10; exit 1; }
expect "$c/mvn.log" "CFGREAD_FILES_DIR to copy the additional files to a folder before"
"$JAVAC" -proc:none -cp "$OUT/cfgread.jar" -d "$OUT/apps" "$HERE/runtime/app/CfgApp.java" 2>&1 | grep -v '^Picked up'
cfg() {  # mode, then environment (VAR=value ...) and java options: runs CfgApp in a new folder of its own
  local mode=$1; shift
  local w=$OUT/cfg-run/$mode; rm -rf "$w"; mkdir -p "$w"
  local envs=() opts=()
  for x in "$@"; do case $x in -*) opts+=("$x") ;; *) envs+=("$x") ;; esac; done
  (cd "$w" && env -u LD_LIBRARY_PATH "${envs[@]}" "$JAVA" --enable-native-access=ALL-UNNAMED \
      -Dnative-to-ffm.extract.dir="$OUT/extract" "${opts[@]}" -cp "$OUT/apps:$OUT/cfgread.jar" CfgApp "$mode" > "$w/run.log" 2>&1)
}
cfg none;    expect "$OUT/cfg-run/none/run.log" "none: at load -1, now -1, table -1 (CFGREAD_FILES_DIR)"
cfg copy;    expect "$OUT/cfg-run/copy/run.log" "copied: [settings.cfg, tables/a.txt], loaded false"
             expect "$OUT/cfg-run/copy/run.log" "copy: at load 42, now 42, table 5"
cfg keep;    expect "$OUT/cfg-run/keep/run.log" "keep: at load 7, now 7, table 5"
cfg replace; expect "$OUT/cfg-run/replace/run.log" "replace: at load 42, now 42, table 5"
cfg some;    expect "$OUT/cfg-run/some/run.log" "some: [conf/tables/a.txt] 5, settings.cfg there: false"
cfg unknown; expect "$OUT/cfg-run/unknown/run.log" "unknown: nope.cfg is not one of the additional files [settings.cfg, tables/a.txt]"
cfg variable CFGREAD_FILES_DIR=.
expect "$OUT/cfg-run/variable/run.log" "variable: at load 42, now 42, table 5"
cfg property -DCFGREAD_FILES_DIR=.
expect "$OUT/cfg-run/property/run.log" "property: at load 42, now 42, table 5"
# from the folder CFGREAD_LIBRARY_DIR names (its own settings.cfg), not the jar
lib=$OUT/cfg-lib; rm -rf "$lib"; mkdir -p "$lib/tables"
cp "$c"/target/generated-resources/native-to-ffm/com/vendorcfgread/cfgread/native/linux-x86_64/*.so "$lib/"
echo 99 > "$lib/settings.cfg"; echo 6 > "$lib/tables/a.txt"
cfg folder CFGREAD_LIBRARY_DIR="$lib" CFGREAD_FILES_DIR=.
expect "$OUT/cfg-run/folder/run.log" "folder: at load 99, now 99, table 6"
ls -A "$OUT/cfg-run/copy" | grep -q '\.part$' && { echo "runtime: files: a .part file left"; fail=1; }
for m in none copy keep replace some unknown variable property folder; do
  grep -q "Exception\|Error" "$OUT/cfg-run/$m/run.log" && { echo "runtime: files ($m):"; cat "$OUT/cfg-run/$m/run.log"; fail=1; }
done

# --- arrays: only the parameters providerArrayParameters names are arrays (golden's array-params-exact case) ------
r=$OUT/arrays
mkdir -p "$r/sdk/lib" && cp -r "$HERE/cases/array-params-exact/include" "$r/sdk/"
c++ -std=c++17 -fPIC -shared -I "$r/sdk/include" -o "$r/sdk/lib/libshop.so" "$HERE/runtime/arrays/shop.cpp"
arrays_pom() {  # the entries, comma-separated
  local x entries=""
  for x in $(echo "$1" | tr , ' '); do entries="$entries<providerArrayParameter>$x</providerArrayParameter>"; done
  pom arrays "<providerArrayParameters>$entries</providerArrayParameters>"
}
# one name in three functions, unqualified: the goal stops and says which ones, and what to write
arrays_pom "oranges=CAP"
if bindings arrays; then echo "runtime: arrays: the goal accepted an entry that names 3 functions' parameters"; fail=1; fi
expect "$r/mvn.log" "--array-params: 'oranges=CAP' names a parameter of 3 functions: updateStore, addOrange, restock"
expect "$r/mvn.log" "name the function whose oranges is an array (updateStore.oranges=CAP)"
# a typo: stops too (it would leave the array passed as one orange)
arrays_pom "updateStore.orangs=CAP"
if bindings arrays; then echo "runtime: arrays: the goal accepted an entry that names nothing"; fail=1; fi
expect "$r/mvn.log" "updateStore has no parameter orangs. Pointer parameters (the near names first): updateStore.oranges"
# as meant: only those named
arrays_pom "updateStore.oranges=CAP,*.stock=SHELF,fill.items=CAP,shop::total.values=3"
bindings arrays || { echo "runtime: arrays: the goal failed"; grep "ERROR" "$r/mvn.log" | head -10; exit 1; }
expect "$r/mvn.log" "arrays    updateStore.oranges[CAP], shelve.stock[SHELF], unshelve.stock[SHELF], shop::fill.items[CAP], shop::total.values[3]"
"$JAVAC" -proc:none -cp "$OUT/arrays.jar" -d "$OUT/apps" "$HERE/runtime/app/ShopArrays.java" 2>&1 | grep -v '^Picked up'
log=$OUT/apps/arrays.log
run_java "$log" "apps:arrays.jar" ShopArrays
expect "$log" "updateStore: 10041.0 10.25"
expect "$log" "update: 9 2 18041.0"
expect "$log" "addOrange: 7000.5"
expect "$log" "restock: 8003.0 3.0"
expect "$log" "shelve: 3000.0 -3000.0"
expect "$log" "lastFour: 4000.0"
expect "$log" "fill: 10003.0 Orange[id=4, weight=1.5]"
expect "$log" "total: 6"
expect "$log" "short: oranges has 1 elements, the C function expects 4"
expect "$log" "mix: Orange[id=3, weight=0.75]; count: 42; name: 5"
grep -q "Exception\|Error" "$log" && { echo "runtime: arrays:"; cat "$log"; fail=1; }

[ $fail = 0 ] && echo "runtime: two vendors, two versions, one jar twice, wire, layout check, net, values, fruit, broken, gamma, zeta, tmp, files and arrays as expected"
exit $fail
