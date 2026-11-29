# Testing

Four scripts, each for a different part, and `src/test/all.sh`, which runs them in order (samples.sh and
runtime.sh only if Maven is there). None of them is part of `mvn install`: they need jextract and a C++
compiler, which Maven Central does not provide.

| script | tests | needs | when |
|---|---|---|---|
| `src/test/golden.sh` | CppToC, jextract, RecordGen on every case: all output vs `src/test/expected/`, and that the Java compiles; each case's layout probe compiled and compared (RecordGen `--layouts`) | JDK 25 (`JAVA`), jextract (`JEXTRACT`), `c++` (`CXX`) | every change in `src/main` |
| `src/test/exceptions.sh` | the safe wrapper at run time: every kind of C++ exception, reported right | JDK 25, `c++`, `cc` | safe wrapper, `safe_runtime.cpp`, error reporting |
| `src/test/samples.sh` | the Maven goal in real Maven: the samples with their minimal POMs, the defaults it logs, the jar resources (and their load order), the errors for missing settings; and the dependencies sample run from its jar | the plugin installed, Maven (`MVN`), JDK 25, jextract, `c++` | `GenerateMojo`, `elf/`, defaults, bundling, loading |
| `src/test/runtime.sh` | generated bindings beyond one jar on one class path: two vendors together, two versions in two class loaders, one jar twice; packed/aligned structs, unknown enum values, a 64 KB argument, a define in `providerDefines` (and in `safeWrapperCompilerOptions` only: the build must stop); a provider shipped as `libgamma.so.1` with its own libstdc++, `force`, a hand-written file kept | the same as samples.sh | `NativeLibraryLoader`, `RecordSupport`, `RecordWriter`, layouts, `GenerateMojo` |

`golden.sh` and `exceptions.sh` compile the generators themselves (`generators.sh`, with `javac` next to `JAVA`):
no Maven needed. `samples.sh` uses the installed plugin, so run `mvn install` (or `install-offline.sh`) first.

## golden.sh

* Runs each `case_` line: CppToC with the given options, jextract on the safe wrapper header, RecordGen with
  package `gen`, then `javac` on the result. A case whose Java does not compile gets a `javac.log` in its output,
  which then differs from expected.
* Logs are normalized (`<out>`, `<project>`, `<tmp>` instead of paths); the runtime classes are kept for
  `device-registry` only.
* Each case's `c/src/<n>_layouts.cpp` is compiled with `$CXX` and the include folders of its `--include-dir`
  options (`PROBE_FLAGS=...` before a case adds options for it only); its output is `layouts.txt`, passed to
  RecordGen as `--layouts`. A case whose headers cannot be compiled together gets a `probe.log` instead
  (include-guards, on purpose).
* `golden.sh --update` replaces `src/test/expected/` with the current output. Keep a copy first if the project is
  not in git: `cp -r src/test/expected /tmp/expected-before`, then `diff -r /tmp/expected-before src/test/expected`.
* Reading a diff: a changed test header shifts the line numbers in `cpptoc.log` warnings; a template change shows
  in `device-registry/java/gen/runtime` (or in every case for `internal/NativeLibraryLoader.java`, `SafeCalls.java`);
  a `safe_runtime.cpp` change shows in every `*_safe.cpp`.

| case | input | covers |
|---|---|---|
| device-registry | `cases/device-registry` | the typical provider: references, arrays, enums, strings, `void**`; `--module`, `--files`, a versioned dependency in `--libraries` |
| multi-header-all / -two | `samples/multi-header` | eight headers, subfolders, `--exclude`, only the needed headers converted |
| matlab | `samples/matlab` | MATLAB Coder style: `rtwtypes.h`, namespaces, `double y[3]`, `coder::array` |
| cpp-features | `cases/cpp-features` | hard C++: classes, `enum class`, `constexpr`, overloads, macros, `#if` blocks |
| include-guards, c-enums, array-params, many-fields | `cases/*` | guards, C enum forms, array sizes (and `--auto-load false`), 40 fields (chunked code) |
| exceptions | `cases/exceptions` | `--exceptions`, `--exception-headers` |
| layouts | `cases/layouts` | packed (three spellings), `alignas` (struct, member), `aligned(N)`, `#pragma pack`, bit-fields (opaque); `.withByteAlignment(16)` in `LAYOUT` |
| layout-mismatch | `cases/layout-mismatch` | `PROBE_FLAGS=-DCONFIG_V2`: RecordGen's layout error (no Java written) |
| missing-header, unknown-option | | the error messages |

## samples.sh

Copies `samples/matlab`, `samples/multi-header` and `samples/dependencies` into `target/samples-test/`, builds
each stand-in library (`dependencies/build-provider.sh`: three libraries, versioned SONAMEs, symbolic links, no
rpath), runs `mvn generate-sources` (only the plugin runs: no compiler or jar plugin needed), compiles the
generated Java, and checks the logged defaults, the load order and the bundled files. For `dependencies` it then
builds the jar, compiles `app/Main.java` against it, renames the provider's `lib/` and the safe wrapper's folder
away, and runs the application without `LD_LIBRARY_PATH`: the calls must work (one throws from the deepest
library), the verbose log must show the four libraries loaded in order, and with `TELEMETRY_LIBRARY_DIR` naming
no folder, two calls must fail with the same message while the rest of the API still works; with
`-D...autoLoadNativeLibraries=false`, a call before loading must be an `IllegalStateException`, and
`NativeLibraries.load(folder)` must then make it work. The build-time switch is checked too (`-Dnative-to-ffm.autoLoadNativeLibraries=false`). Then a project with
no configuration (must fail with "set providerDir") and a provider folder with two top libraries (must fail
naming both). It also checks: a second run is "up to date" and rewrites nothing, a changed header regenerates;
the system floor (GLIBC_..., GLIBCXX_...) in the log and in `libraries.txt`; 10,000 virtual-thread calls; a jar
whose `libraries.txt` does not match its classes; a dependency in another folder, without and with
`providerLibrarySearchDirs`. Options:
`MVN=/opt/maven/bin/mvn`, `MVN_OPTS="-o -Dmaven.repo.local=/path"` for offline runs.

## runtime.sh

Builds small vendor SDKs in `target/runtime-test/` (headers and a library made by the script, or
`runtime/wire/`), a bindings project per SDK (a generated POM with `providerDir` and the configuration of the
test), runs the goal, compiles the output into a jar, and runs the applications in `runtime/app/`: `Both` (alpha
and beta on one class path, each first), `TwoLoaders` + `Probe` (alpha v1 and v3 in two class loaders: the second
must fail with "One version of a native library per process"; v1 twice: both work), `Wire` (each line checked),
and a one-line `Gamma`. The extraction folder (`-Dnative-to-ffm.extract.dir`) must be empty after each JVM exits.

## Without network access

* `golden.sh` and `exceptions.sh` need no Maven repository at all.
* `samples.sh` and `runtime.sh` need only the plugin in the repository they use (`MVN_OPTS="-o -Dmaven.repo.local=..."`).
* Building the plugin with `mvn install` needs the build plugins from a repository (maven-plugin-plugin among
  them). In a network without one, build it outside and bring the jar in (README "Air-gapped environments").

## A bindings project end to end

The generator's tests stop at generated sources. For run-time behaviour (loading from the jar, the variable
folder, additional files, the module boundary), use a project that depends on the plugin: the companion
`banana-native-bindings` project (with `BindingsJarTest`) and `banana-app` (35 tests against the jar) are
examples. `-Xlog:library=info` on the JVM shows each library load and its path.
