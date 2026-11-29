# AGENTS.md: native-to-ffm-bindings-generator

Read this first. It is the short version of everything an agent (or a new maintainer) needs before touching the code;
the working plan is the skill in `.claude/skills/native-to-ffm-generator/SKILL.md`, and it points to the details.

## What this is

A Maven plugin (goal `native-to-ffm:generate`, phase `generate-sources`) that turns a provider's **C++ headers and
Linux shared library** into a **Java 25 FFM API**, and puts the library into the jar with it:

```
provider/include/*.hpp ─► CppToC ─► C views + safe wrapper (C++) + model.json ─► BuildSafeLib ─► lib<name>_safe.so
                                   + <name>_layouts.cpp ─► BuildSafeLib (compiled, run) ─► <name>_layouts.txt ─► RecordGen --layouts
provider/lib/lib<x>.so ─► LoadOrder: its DT_NEEDED libraries in provider/lib, in load order ─┐       │
                          (all bundled into the jar: <base>/native/linux-<arch>/ + libraries.txt) ◄──┘
                                   safe wrapper header ─► jextract ─► <base>.ffi
                                   model.json + <base>.ffi ─► RecordGen ─► <base>.api / .types / .runtime / .internal
                                                                           (NativeLibraryLoader loads it all, on the first call)
```

A project sets only `providerDir` (plus `providerHeaders` and `providerArrayParameters` when it needs them);
everything else has a default (`GenerateMojo.settings()`).

## Rules that must hold

1. **Linux only.** No Windows or macOS code, scripts, branches or docs. (The C++ parser still skips `__declspec`,
   `__stdcall` and the like in provider headers: cross-platform SDK headers contain them on Linux too.)
2. **No dependencies.** The plugin jar is self-contained for air-gapped networks: only `provided` Maven API, an
   enforcer rule bans anything else. Do not add libraries (there is a small JSON reader/writer in each generator).
3. **Minimal configuration.** A new parameter is optional, gets its default in `GenerateMojo.settings()`, is logged
   there when it matters, and is documented in README's parameter tables (with its default) and in its Javadoc.
   Anything that changes the output must also go into `GenerateMojo.inputs()`, the up-to-date check's fingerprint:
   otherwise a build skips the regeneration it needs.
4. **The user never handles native code.** The libraries the provider library needs are found at build time
   (`io.nativeffm.elf`, from its DT_NEEDED entries) and bundled; the generated `NativeLibraryLoader` loads them, in
   order, on the first API call, by full path only (`System.load`), from the `<LIB>_LIBRARY_DIR` folder, the jar,
   or their generation paths. Never `System.loadLibrary`, never `LD_LIBRARY_PATH`, never jextract's `--library` or
   `--use-system-load-library`, never a static initializer that loads (a failure must be a clear
   `UnsatisfiedLinkError` on every call, not `ExceptionInInitializerError`). Nothing the user must call or set:
   automatic loading is the default; turning it off (`autoLoadNativeLibraries`, or
   `-D<base>.autoLoadNativeLibraries=false`) hands it to the application, through `NativeLibraries` in `.runtime`.
5. **CppToC is the only code that reads C/C++.** RecordGen reads the model (JSON) and jextract's compiled output
   (by reflection), nothing else. The model is the contract between them.
6. **The generated API**: `.api`, `.types`, `.runtime` are exported by the generated module; `.internal` and `.ffi`
   are not. The Java runtime classes are templates in `src/main/resources/io/nativeffm/recordgen/template/`.
   jextract's bindings find their functions through `NativeLibraryLoader.SYMBOLS` (the safe wrapper library alone),
   never `SymbolLookup.loaderLookup()`: another bindings jar in the same class loader exports the same names.
8. **Layouts are checked, never assumed.** What changes a struct's layout (a define, a pragma, an attribute) must
   reach the C views and jextract as it reaches the C++ compiler; the build's layout probe compares them. A struct
   Java cannot read or write exactly (bit-fields) is opaque, never a value class with fields missing.
9. **One version of a native library per process.** The loader refuses a second version of a library it is
   about to load (by content); keep that check when changing how libraries are loaded.
7. **Output is golden-tested.** Every change to generated files must be intended: run `src/test/golden.sh`, review
   the diff, then `--update`.

## Commands

```sh
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/all.sh        # all four below, in order
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/golden.sh      # generators: output vs src/test/expected
JAVA=/path/jdk-25/bin/java src/test/exceptions.sh                         # safe wrapper: every exception kind, at run time
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/samples.sh    # the Maven goal and its defaults (plugin installed)
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/runtime.sh    # two vendors, two versions, layouts, enums (plugin installed)
mvn install                                                               # build and install the plugin
java -cp target/classes io.nativeffm.cpptoc.CppToC --help                 # each generator runs alone too (RecordGen, BuildSafeLib)
```

## Where to read more

| need | file |
|---|---|
| the plan for a change, the file map, playbooks | `.claude/skills/native-to-ffm-generator/SKILL.md` and its `references/` |
| how each stage works, the model format, review order, the design's trade-offs | `DESIGN.md` |
| what users see: parameters, generated API, exceptions, loading | `README.md` |
