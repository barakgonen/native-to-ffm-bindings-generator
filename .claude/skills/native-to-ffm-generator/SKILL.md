---
name: native-to-ffm-generator
description: Plan and carry out changes to the native-to-ffm-bindings-generator Maven plugin (Linux C++ headers and .so -> safe C wrapper -> jextract -> Java 25 FFM API in a jar). Use when changing, debugging, testing, reviewing or extending the generator: its Maven parameters and defaults, the C++ parser, the safe wrapper, the generated Java runtime, or native library loading.
---

# Working on native-to-ffm-bindings-generator

The rules in `AGENTS.md` (project root) always apply: Linux only, no dependencies, minimal configuration, load by
full path, CppToC alone reads C++, golden-tested output. This skill is the plan to follow for a change; the
`references/` files hold the details, and are loaded only when a step needs them.

## The system in one screen

```
GenerateMojo.execute()                                  src/main/java/io/nativeffm/maven/GenerateMojo.java
  up-to-date check  Fingerprint of inputs + outputs vs target/native-to-ffm/generate-<id>.state: skip if equal
  settings()        defaults + checks + the log lines (provider headers / provider library / native libraries /
                    Java API / safe wrapper); LoadOrder: the provider library's dependencies, in load order
  1 CppToC          headers -> target/safe-wrapper/{include/*.h, include/<n>_safe.h, src/<n>_safe.cpp,
                    src/<n>_layouts.cpp, <n>_model.json}
  2 BuildSafeLib    <n>_safe.cpp -> target/safe-wrapper/lib/lib<lib>_safe.so (c++ -shared, rpath $ORIGIN);
                    <n>_layouts.cpp -> compiled, run -> lib/<n>_layouts.txt (the C++ compiler's struct layouts)
  3 bundle()        every .so, under its SONAME, in libraries.txt order (+ "# api <id>", + additionalFiles) ->
                    target/generated-resources/native-to-ffm/<base>/native/linux-<arch>/
  4 jextract        <n>_safe.h -> target/generated-sources/jextract (<base>.ffi)
  5 RecordGen       model + ffi (reflection) -> target/generated-sources/ffm-api (<base>.api/.types/.runtime/.internal);
                    --layouts: jextract's layouts vs the C++ compiler's (a difference stops the build); the ffi's
                    loaderLookup() -> NativeLibraryLoader.SYMBOLS (the safe wrapper library alone)
```

| package | contents | from |
|---|---|---|
| `<base>.api` | one class per header: functions as static methods, `#define`s as constants | `ApiWriter` |
| `<base>.types` | one immutable class per struct, one enum per enum, one handle class per opaque type, one interface per callback typedef | `RecordWriter`, `EnumWriter`, `HandleWriter`, `CallbackWriter` |
| `<base>.runtime` | NativeArray, Pointer, Ref, SafeWrapper, SafeError, SafeException, SafeErrorHandler, AdditionalFiles, NativeLibraries (loading by hand, if automatic loading is off), NativeRecord, NativeEnum, NativeHandle, NativeCallback | `template/runtime/*.java` |
| `<base>.internal` | RecordSupport, Callbacks (the upcall stubs), SafeCalls (`ready()` before every call: loads, checks layouts, once), NativeLibraryLoader (loading, lazy, in order) | `template/internal/*.java`, filled by RecordGen |
| `<base>.ffi` | jextract's bindings of the safe wrapper | jextract |

File map (every source file, one line each), the model's format and the data flow: `references/architecture.md`.

## The plan for a change

Follow the steps in order; each says what to read, so the context stays small.

### 1. Classify the change

| the change is about | stage | start reading |
|---|---|---|
| a Maven parameter, a default, the log, bundling | the goal | `GenerateMojo.java`; README "Parameters" |
| which native libraries are bundled, their names, their order | the goal | `elf/LoadOrder.java`, `elf/ElfFile.java`; README "Native libraries" |
| loading at run time: when, from where, errors, cleanup, automatic or not | template | `template/internal/NativeLibraryLoader.java`, `SafeCalls.java`, `template/runtime/NativeLibraries.java`; the `autoLoadNativeLibraries` parameter -> RecordGen `--auto-load` |
| a C++ construct not parsed, a wrong C view, a header skipped | CppToC | `references/architecture.md` (CppToC stages), then `Parser`/`TypeParser`/`Preprocessor`/`CView` |
| which headers are read or converted | CppToC | `Selection.java` |
| the safe wrapper's C++ (NULL checks, try/catch, exception mapping) | CppToC | `SafeWrapper.java`, `src/main/resources/io/nativeffm/cpptoc/safe_runtime.cpp` |
| compiling or linking the safe wrapper | BuildSafeLib | `BuildSafeLib.java` |
| what CppToC tells RecordGen | the model | `ModelWriter.java` and `recordgen/Model.java` (both sides, always together) |
| Java types for C types, names, nested structs | RecordGen | `Types.java`, `Jextract.java` |
| how a parameter is passed (Ref, NativeArray, String...) | RecordGen | `Api.java` (`ParamKind`), `ApiWriter.java` |
| the value classes | RecordGen | `RecordWriter.java` |
| runtime behaviour: errors, arrays, loading, files | templates | `template/runtime/*`, `template/internal/*` |

### 2. Reproduce it before changing anything

* Generator behaviour: add or extend a case in `src/test/cases/<case>/include/` and a `case_` line in
  `src/test/golden.sh`, or run the generator alone (`java -cp target/classes io.nativeffm.cpptoc.CppToC --help`).
* Goal behaviour (parameters, defaults, errors, bundling): `src/test/samples.sh`, or a scratch project with
  `-Dnative-to-ffm.providerDir=...`; the log lines show what every default became.
* Loading: `src/test/samples.sh` runs the dependencies sample from its jar; `-Dnative-to-ffm.verbose=true`.
* Run-time behaviour: `src/test/exceptions.sh`, or a bindings project (see `references/testing.md`).

### 3. Make the change, the way this code base does it

* Keep each stage's responsibility (step 1 table). If RecordGen needs new information about the C++ code, CppToC
  must put it into the model: change `ModelWriter` and `Model` together.
* A new Maven parameter: `references/playbooks.md` "Add a parameter" (optional, default in `settings()`, CLI
  option on the generator, README table, Javadoc).
* Generated code must stay deterministic (sorted, no timestamps, no absolute paths in Java sources other than the
  generation folders of unbundled libraries).
* Messages say what to do: `set providerLibrary to ...`, not `invalid configuration`.
* Comments and docs: plain sentences, what and why; no Windows or macOS notes.

Recipes for the usual changes: `references/playbooks.md`.

### 4. Test

```sh
JAVA=.../jdk-25/bin/java JEXTRACT=.../jextract src/test/all.sh               # all four, in order
JAVA=.../jdk-25/bin/java JEXTRACT=.../jextract src/test/golden.sh             # always
JAVA=.../jdk-25/bin/java src/test/exceptions.sh                              # safe wrapper or error reporting touched
JAVA=... JEXTRACT=... src/test/samples.sh                                    # GenerateMojo touched (plugin installed first)
JAVA=... JEXTRACT=... src/test/runtime.sh                                    # loading, layouts, records touched (plugin installed)
```

`golden.sh` failing means the output changed. If the change is meant to change it: `golden.sh --update`, then read
the diff of `src/test/expected/` file by file and check that every difference is intended (line numbers in logs
shift when a test header changes: that is expected). How the scripts work, the cases, and how to test without
network: `references/testing.md`.

### 5. Document

| what changed | update |
|---|---|
| anything a user sets or sees | `README.md` (parameter tables with defaults, the affected section) |
| how a stage works, the model, a new file | `DESIGN.md` |
| the file layout, the rules, the commands | `AGENTS.md` and this skill (`references/architecture.md` file map) |
| a sample's configuration | its `README.md` and `pom.xml` |

### 6. Done when

- [ ] `golden.sh` prints `golden: identical`, and every change in `src/test/expected/` was reviewed
- [ ] `exceptions.sh`, `samples.sh` and `runtime.sh` pass, if their area was touched
- [ ] no new dependency in `pom.xml`; nothing Windows- or macOS-specific anywhere
- [ ] a project with only `providerDir` set still builds (`samples.sh` checks it)
- [ ] anything new that changes the output is in `GenerateMojo.inputs()` (or the up-to-date check skips it)
- [ ] README, DESIGN.md and this skill describe the new behaviour

## Debugging a user's build

1. The log lines at the start of the goal show every resolved default and the native libraries in load order:
   compare them with what the user expects. `java -cp <plugin jar> io.nativeffm.elf.LoadOrder <lib.so>` shows a
   provider library's dependencies without a build.
2. `target/safe-wrapper/` holds everything intermediate: C views, `<n>_safe.cpp`, `<n>_model.json`, the
   compile command (`lib/lib<x>_safe.so.command`). `cpptoc` lines in the log say which headers were bridged,
   converted or skipped, and why.
3. Warnings name the header line of everything skipped (templates, `std::` types, operators...).
4. At run time: `-Dnative-to-ffm.verbose=true` logs every library as it loads; an `UnsatisfiedLinkError` from
   `NativeLibraryLoader` says which library, from where, and what to set ("is loaded in this process already":
   two versions in one JVM, see README "Deploying"); a `LinkageError` from the layout check means the C view and
   the C++ library disagree on a struct (see README "Layout check").
   At build time, "the C views lay out N structs differently": compare `target/safe-wrapper/lib/<n>_layouts.txt`
   (C++) with the struct's `LAYOUT` in `target/generated-sources/jextract`; usually a define given to the compiler
   only (`safeWrapperCompilerOptions` instead of `providerDefines`).
5. `mvn -X` shows the parameters Maven passed to the goal. An "up to date" build skipped the generation:
   `-Dnative-to-ffm.force=true` regenerates.
6. A deployment that fails with ``version `GLIBC_...' not found``: the build log's "runs where the system has at
   least" (and `libraries.txt` in the jar) says what the target needs; build on an older Linux.
7. The trade-offs the design accepts, and why, are in DESIGN.md "Design decisions and trade-offs": read them
   before proposing to change one.
