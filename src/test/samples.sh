#!/bin/bash
# Test of the Maven goal (GenerateMojo) and of what it generates at run time: runs native-to-ffm:generate in real
# Maven on the three sample projects, as they are configured (providerDir and little else: the defaults do the
# rest), compiles what it writes, and checks the defaults it chose and what it bundled. For the dependencies sample
# (a provider library that needs two more of the provider's libraries), it then builds the jar and runs an
# application with it: with the provider's folder gone and no LD_LIBRARY_PATH, the libraries must load from the
# jar, in their order, by themselves. Then the errors a project gets for a missing or ambiguous setting.
#
#   src/test/samples.sh
#
# Needs the plugin in the local Maven repository (mvn install, or install-offline.sh), Maven (MVN, default: mvn),
# a JDK 25 (JAVA, default: java on the PATH), jextract (JEXTRACT, default: jextract on the PATH) and c++. Extra
# Maven options in MVN_OPTS (offline: MVN_OPTS="-o -Dmaven.repo.local=/path/to/repo"). The samples are copied into
# target/samples-test first: the source tree stays clean. Only the generate-sources phase runs, so the project's
# other Maven plugins (compiler, jar...) are not needed.
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
PLUGIN=$(cd "$HERE/../.." && pwd)
MVN=${MVN:-mvn}
MVN_OPTS=${MVN_OPTS:-}
JAVA=${JAVA:-java}
case $JAVA in */*) JAVAC=${JAVA%/*}/javac ;; *) JAVAC=javac ;; esac
JEXTRACT=${JEXTRACT:-jextract}
VERSION=$(sed -n 's|^    <version>\(.*\)</version>|\1|p' "$PLUGIN/pom.xml" | head -1)
OUT=$PLUGIN/target/samples-test
rm -rf "$OUT" && mkdir -p "$OUT"
fail=0

# Maven runs on the JDK in JAVA: the plugin needs JDK 25 in Maven's JVM
JDK_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v "$JAVA")")")")

# mvn in folder $1, the rest: Maven arguments; output in $1/mvn.log
mvn_in() {
  local dir=$1; shift
  (cd "$dir" && JAVA_HOME=$JDK_HOME "$MVN" -B $MVN_OPTS -Djextract.executable="$JEXTRACT" "$@") > "$dir/mvn.log" 2>&1
}
expect() {  # file, text: the file must contain the text
  grep -qF -- "$2" "$1" || { echo "samples: $(basename "$(dirname "$1")"): no '$2' in $(basename "$1")"; fail=1; }
}
exists() {  # path
  [ -e "$1" ] || { echo "samples: missing ${1#$OUT/}"; fail=1; }
}

# name, library, stand-in source (or a build script), package: a sample project, its defaults, its jar resources,
# its Java
sample() {
  local name=$1 lib=$2 src=$3 pkg=$4 w=$OUT/$1
  cp -r "$HERE/samples/$name" "$w" && rm -rf "$w/target" "$w/lib"
  case $src in
    *.sh) "$w/$src" > "$w/build.log" 2>&1 ;;
    *) mkdir -p "$w/lib" && c++ -std=c++17 -shared -fPIC -I "$w/include" -o "$w/lib/lib$lib.so" "$w/$src" ;;
  esac || { echo "samples: $name: the stand-in library does not build"; fail=1; return; }
  mvn_in "$w" generate-sources || { echo "samples: $name: the goal failed:"; grep "ERROR" "$w/mvn.log" | head -5; fail=1; return; }
  expect "$w/mvn.log" "provider library: $w/lib/lib$lib.so (the lib*.so in lib/ that no other library there needs)"
  expect "$w/mvn.log" "Java API: $pkg.api, .types, .runtime (basePackage default), module $pkg"
  expect "$w/mvn.log" "safe wrapper: $w/target/safe-wrapper (${lib}_safe.h, ${lib}_safe.cpp)"
  local res=$w/target/generated-resources/native-to-ffm/${pkg//./\/}/native
  exists "$res/linux-$(uname -m | sed 's/amd64/x86_64/; s/arm64/aarch64/')/lib$lib.so"
  exists "$res/linux-$(uname -m | sed 's/amd64/x86_64/; s/arm64/aarch64/')/lib${lib}_safe.so"
  exists "$w/target/generated-sources/ffm-api/module-info.java"
  # the goal's own log, with the build machine's details
  local blog=$w/target/native-to-ffm-build.log
  exists "$blog"
  expect "$blog" "[INFO] build machine: Linux "
  expect "$blog" "[INFO] free space: "
  expect "$blog" "free, for the build's output"
  expect "$blog" "[INFO] tools: C++ compiler "
  expect "$blog" "[INFO] native-to-ffm: done"
  "$JAVAC" -proc:none -d "$w/target/classes" $(find "$w/target/generated-sources" -name '*.java') > "$w/javac.log" 2>&1 \
      || { echo "samples: $name: the generated Java does not compile:"; grep -v "^Picked up" "$w/javac.log" | head -5; fail=1; }
}

sample matlab       sensor sensor_impl.cpp io.nativeffm.samples.sensor
expect "$OUT/matlab/mvn.log" "and in io/nativeffm/samples/sensor/native/files/: [sensor.cfg]"
grep -qE "runs where the system has at least: GLIBC_[0-9.]+, GLIBCXX_[0-9.]+, CXXABI_[0-9.]+, GCC_[0-9.]+ \(.*libc\.so\.6 GLIBC_" "$OUT/matlab/mvn.log" \
  || { echo "samples: matlab: no system floor (GLIBC_..., GLIBCXX_...) in mvn.log"; fail=1; }
# nothing changed: the second run skips the generation, and leaves the generated files as they are
mvn_in "$OUT/matlab" generate-sources || { echo "samples: matlab: the second run failed"; fail=1; }
expect "$OUT/matlab/mvn.log" "up to date: the headers, libraries, additional files and configuration are as they were"
[ "$(find "$OUT/matlab/target/generated-sources" -type f -newer "$OUT/matlab/target/native-to-ffm" | wc -l)" = 0 ] \
  || { echo "samples: matlab: an up-to-date run rewrote generated files"; fail=1; }
echo "// changed" >> "$OUT/matlab/include/sensor.h"                    # a header changed: generated again
mvn_in "$OUT/matlab" generate-sources || { echo "samples: matlab: the run after a change failed"; fail=1; }
grep -q "up to date" "$OUT/matlab/mvn.log" && { echo "samples: matlab: a changed header did not regenerate"; fail=1; }
expect "$OUT/matlab/mvn.log" "RecordGen: wrote"
sample multi-header devreg provider.cpp     io.nativeffm.samples.devreg
expect "$OUT/multi-header/mvn.log" "every header but [internal/**]"
expect "$OUT/multi-header/mvn.log" "excluded  device_registry_impl.hpp"
expect "$OUT/multi-header/mvn.log" "native libraries, in load order: libdevreg.so, libdevreg_safe.so; from the system:"

# A provider library that needs two more of the provider's libraries, with versioned SONAMEs and no rpath
sample dependencies telemetry build-provider.sh io.nativeffm.samples.telemetry
d=$OUT/dependencies
ORDER="libtelemetry_base.so.2, libtelemetry_math.so.1, libtelemetry.so, libtelemetry_safe.so"
expect "$d/mvn.log" "native libraries, in load order: $ORDER; from the system: libstdc++.so.6"
index=$d/target/generated-resources/native-to-ffm/io/nativeffm/samples/telemetry/native/linux-$(uname -m | sed 's/amd64/x86_64/')/libraries.txt
expect "$index" "# needs from the system: libstdc++.so.6 GLIBCXX_"
[ "$(grep -v '^#' "$index" | tr '\n' ',' | sed 's/,/, /g; s/, $//')" = "$ORDER" ] \
  || { echo "samples: dependencies: libraries.txt is not in load order:"; cat "$index"; fail=1; }
# the jar, as mvn package would build it (the classes and the generated resources), and an application of it
cp -r "$d/target/generated-resources/native-to-ffm/." "$d/target/classes/"
"${JAVA%/*}/jar" --create --file "$d/telemetry-bindings.jar" -C "$d/target/classes" . 2>/dev/null \
  || jar --create --file "$d/telemetry-bindings.jar" -C "$d/target/classes" .
"$JAVAC" -cp "$d/telemetry-bindings.jar" -d "$d/app-classes" "$d/app/Main.java" > "$d/app-javac.log" 2>&1 \
  || { echo "samples: dependencies: the application does not compile"; fail=1; }
mv "$d/lib" "$d/lib.gone"; mv "$d/target/safe-wrapper" "$d/target/safe-wrapper.gone"     # only the jar is left
run_app() {  # output in $d/run.log
  (cd "$d" && env -u LD_LIBRARY_PATH "$JAVA" --enable-native-access=ALL-UNNAMED -cp app-classes:telemetry-bindings.jar \
      "$@" > run.log 2>&1)
}
run_app -Dnative-to-ffm.verbose=true -Dnative-to-ffm.extract.dir="$d/extract" Main \
  || { echo "samples: dependencies: the application failed:"; grep -v "^Picked up" "$d/run.log" | head -5; fail=1; }
expect "$d/run.log" "from the jar ($d/extract/native-to-ffm-"
[ -d "$d/extract" ] && [ -z "$(ls -A "$d/extract")" ] \
  || { echo "samples: dependencies: the extraction folder is not deleted at exit: $(ls -A "$d/extract" 2>&1)"; fail=1; }
expect "$d/run.log" "8 threads: [3.0]"
expect "$d/run.log" "10000 virtual threads: [3.0]"
expect "$d/run.log" "mean: 3.0"
expect "$d/run.log" "calibrated: 3.0"
expect "$d/run.log" "error: mean: std::invalid_argument: count 99 is not 1..16 (SAFE_CPP_EXCEPTION)"
expect "$d/run.log" "native-to-ffm: loaded $ORDER from the jar"
[ "$(grep -o 'loaded /[^ ]*/lib[a-z_]*\.so[.0-9]*$' "$d/run.log" | sed 's|.*/||' | tr '\n' ' ')" = \
  "libtelemetry_base.so.2 libtelemetry_math.so.1 libtelemetry.so libtelemetry_safe.so " ] \
  || { echo "samples: dependencies: not loaded in order:"; grep "native-to-ffm:" "$d/run.log"; fail=1; }
# a jar that mixes two builds (its libraries.txt comes from another generation than its classes) says so, rather
# than loading half: per-platform builds of the same headers have the same api id (their folders can be merged)
cp -r "$d/target/classes" "$d/stale-classes"
grep -q '^# api [0-9a-f]\{16\}$' "$(find "$d/stale-classes" -name libraries.txt)" \
  || { echo "samples: dependencies: no api id in libraries.txt"; fail=1; }
sed -i 's/^# api .*/# api 0123456789abcdef/' "$(find "$d/stale-classes" -name libraries.txt)"
"${JAVA%/*}/jar" --create --file "$d/stale.jar" -C "$d/stale-classes" .
(cd "$d" && env -u LD_LIBRARY_PATH "$JAVA" --enable-native-access=ALL-UNNAMED -cp app-classes:stale.jar Main > run.log 2>&1)
expect "$d/run.log" "the jar mixes two builds; rebuild it"
TELEMETRY_LIBRARY_DIR=/nonexistent run_app Main fail
expect "$d/run.log" "attempt 1: UnsatisfiedLinkError: TELEMETRY_LIBRARY_DIR=/nonexistent: no such folder"
expect "$d/run.log" "attempt 2: UnsatisfiedLinkError: TELEMETRY_LIBRARY_DIR=/nonexistent: no such folder"
expect "$d/run.log" "still usable: 4 samples"
# automatic loading off at run time: the application loads them, from a folder of its own
mkdir -p "$d/own-folder" && (cd "$d/own-folder" && "${JAVA%/*}/jar" xf ../telemetry-bindings.jar io/nativeffm/samples/telemetry/native)
own=$d/own-folder/io/nativeffm/samples/telemetry/native/linux-$(uname -m | sed 's/amd64/x86_64/')
run_app -Dio.nativeffm.samples.telemetry.autoLoadNativeLibraries=false Main manual "$own" \
  || { echo "samples: dependencies: loading by hand failed:"; grep -v "^Picked up" "$d/run.log" | head -5; fail=1; }
expect "$d/run.log" "automatic: false, loaded: false"
expect "$d/run.log" "before loading: the native libraries are not loaded, and automatic loading is off (-Dio.nativeffm.samples.telemetry.autoLoadNativeLibraries=false): call NativeLibraries.load()"
expect "$d/run.log" "mean: 3.0, from NativeLibraries.load($own)"
expect "$d/run.log" "another folder: the native libraries are already loaded, from NativeLibraries.load($own): they cannot be loaded again from /tmp"
run_app -Dio.nativeffm.samples.telemetry.autoLoadNativeLibraries=maybe Main bad-switch
expect "$d/run.log" "bad switch: -Dio.nativeffm.samples.telemetry.autoLoadNativeLibraries=maybe: true or false"

# The errors: no configuration at all, then a provider folder with two libraries
e=$OUT/errors && mkdir -p "$e"
cat > "$e/pom.xml" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
  <groupId>org.example</groupId><artifactId>errors</artifactId><version>1</version>
  <build><plugins><plugin><groupId>io.nativeffm</groupId><artifactId>native-to-ffm-bindings-generator</artifactId>
    <version>$VERSION</version><executions><execution><goals><goal>generate</goal></goals></execution></executions>
  </plugin></plugins></build>
</project>
POM
mvn_in "$e" generate-sources && { echo "samples: errors: no providerDir, and the goal did not fail"; fail=1; }
expect "$e/mvn.log" "set providerDir: the provider's root folder"
expect "$e/mvn.log" "[the goal's log, with the build machine's details: target/native-to-ffm-build.log]"
expect "$e/target/native-to-ffm-build.log" "[ERROR] native-to-ffm: FAILED: set providerDir: the provider's root folder"
expect "$e/target/native-to-ffm-build.log" "[INFO] build machine: Linux "
cp "$OUT/multi-header/lib/libdevreg.so" "$OUT/multi-header/lib/libother.so"
mvn_in "$e" generate-sources -Dnative-to-ffm.providerDir="$OUT/multi-header" \
    && { echo "samples: errors: two libraries, and the goal did not fail"; fail=1; }
expect "$e/mvn.log" "several libraries in $OUT/multi-header/lib that no other library there needs (libdevreg.so, libother.so): set providerLibrary"
# automatic loading off at build time: the generated API waits for NativeLibraries.load()
mkdir -p "$e/sdk" && cp -r "$OUT/dependencies/include" "$e/sdk/" && cp -a "$OUT/dependencies/lib.gone" "$e/sdk/lib"
mvn_in "$e" generate-sources -Dnative-to-ffm.providerDir="$e/sdk" -Dnative-to-ffm.autoLoadNativeLibraries=false \
  || { echo "samples: errors: autoLoadNativeLibraries false failed:"; grep ERROR "$e/mvn.log" | head -3; fail=1; }
expect "$e/mvn.log" "the libraries in the jar, loaded by NativeLibraries.load()"
expect "$e/target/generated-sources/ffm-api/org/example/telemetry/internal/NativeLibraryLoader.java" "AUTO_LOAD_DEFAULT = false;"

# a dependency the provider ships in another folder: a warning without providerLibrarySearchDirs, bundled with it
t=$OUT/thirdparty && mkdir -p "$t/sdk/lib/thirdparty" && cp -r "$OUT/dependencies/include" "$t/sdk/"
cp -a "$OUT/dependencies/lib.gone/." "$t/sdk/lib/" && mv "$t/sdk/lib/libtelemetry_base.so.2" "$t/sdk/lib/thirdparty/"
for with in no yes; do
  cat > "$t/pom.xml" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
  <groupId>org.example</groupId><artifactId>thirdparty</artifactId><version>1</version>
  <build><plugins><plugin><groupId>io.nativeffm</groupId><artifactId>native-to-ffm-bindings-generator</artifactId>
    <version>$VERSION</version><executions><execution><goals><goal>generate</goal></goals></execution></executions>
    <configuration><providerDir>\${project.basedir}/sdk</providerDir>
      $([ $with = yes ] && echo "<providerLibrarySearchDirs><dir>\${project.basedir}/sdk/lib/thirdparty</dir></providerLibrarySearchDirs>")
    </configuration>
  </plugin></plugins></build>
</project>
POM
  mvn_in "$t" generate-sources -Dnative-to-ffm.force=true
  if [ $with = no ]; then
    expect "$t/mvn.log" "libtelemetry_base.so.2 (needed by libtelemetry_math.so.1) is neither in the provider's folders nor in this machine's library folders"
  else
    expect "$t/mvn.log" "native libraries, in load order: libtelemetry_base.so.2, libtelemetry_math.so.1, libtelemetry.so, libtelemetry_safe.so;"
  fi
done

[ $fail = 0 ] && echo "samples: the goal works with the defaults (3 samples, one run from its jar, loading by itself and by hand; up to date; 2 errors; autoLoadNativeLibraries false; providerLibrarySearchDirs)"
exit $fail
