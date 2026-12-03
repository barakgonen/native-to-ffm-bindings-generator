# AGENTS.md: native-to-ffm-bindings-generator

Read this first. It is the short version of everything an agent (or a new maintainer) needs before touching the
code. The working plan for a change is the skill in `.claude/skills/native-to-ffm-generator/SKILL.md`, which points
to the details.

## Loading the context (read in this order)

| # | file | what it gives you | when |
|---|---|---|---|
| 1 | this file | what the project is, its rules, the commands | always |
| 2 | `.claude/skills/native-to-ffm-generator/SKILL.md` | how to plan and test a change; how to debug a user's build | any change, any bug |
| 3 | `.claude/skills/native-to-ffm-generator/references/architecture.md` | the file map: which class does what | before reading code |
| 4 | `README.md` | what users see: parameters, the generated API, loading, troubleshooting | a user's question; anything user-visible |
| 5 | `DESIGN.md` | how each stage works inside; why; what changed in each review | a change inside a stage |
| 6 | `references/testing.md`, `references/playbooks.md` | every test and what it covers; step-by-step recipes | writing tests; a recurring kind of change |

The user may give you `llm-context.md` (made by `llm-context.sh`): it has these documents, the projects' `pom.xml`
files, their build logs and the machine's details in one file.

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
everything else has a default (`GenerateMojo.settings()`). Every run writes `target/native-to-ffm-build.log`: the
goal's whole log, the build machine's details first (`GenerateMojo.logMachine()`), the result last.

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
6. **The generated API**: `.api`, `.types` (when there are types), `.runtime` are exported by the generated module;
   `.internal` and `.ffi` are not. The Java runtime classes are templates in
   `src/main/resources/io/nativeffm/recordgen/template/`. jextract's bindings find their functions through
   `NativeLibraryLoader.SYMBOLS` (the safe wrapper library alone), never `SymbolLookup.loaderLookup()`: another
   bindings jar in the same class loader exports the same names.
7. **Output is golden-tested.** Every change to generated files must be intended: run `src/test/golden.sh`, review
   the diff, then `--update`.
8. **Layouts are checked, never assumed.** What changes a struct's layout (a define, a pragma, an attribute) must
   reach the C views and jextract as it reaches the C++ compiler; the build's layout probe compares them. A struct
   Java cannot read or write exactly (bit-fields, `long double`) is opaque, never a value class with fields missing.
9. **One version of a native library per process.** The loader refuses a second version of a library it is
   about to load (by content); keep that check when changing how libraries are loaded.
10. **Say whose failure it is.** A failure of the machine (disk, permissions, memory) says "This is the machine,
    not the code"; an error in the provider's header names the header and line; only an error in generated code
    is called the generator's (`BuildSafeLib.compileFailure`, `GenerateMojo.jextractFailure`).

## When a user reports a problem

Ask for these, in this order, before reading code:

1. The exact `[ERROR]` lines of the build (not a summary).
2. `target/native-to-ffm-build.log` of the bindings project: the machine (JDK, compiler, jextract, free space),
   the settings, every command the goal ran and its output, the result.
3. For "the C views lay out N structs differently": `layout-report.txt` from `collect-layout-report.sh build.log`
   (run in the bindings project), with `--with-headers` if they can share the structs' definitions.
4. The provider header in question, or a stand-in with the same structure (the user may not be allowed to share
   the real one: names can change, the structure must not).
5. Or simply `llm-context.md` (`sh llm-context.sh --with-headers <their projects>`), which has all of the above.

Then reproduce it in a test (a golden case in `src/test/cases/`, or a `runtime.sh` section), fix, and run
everything (`src/test/all.sh`).

## Commands

```sh
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/all.sh        # everything below, in order (about 4 minutes)
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/golden.sh      # the generators: output vs src/test/expected
JAVA=/path/jdk-25/bin/java src/test/exceptions.sh                         # the safe wrapper: every exception kind, at run time
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/samples.sh    # the Maven goal and its defaults (plugin installed)
JAVA=/path/jdk-25/bin/java JEXTRACT=/path/jextract src/test/runtime.sh    # real providers through the goal, called from Java (plugin installed)
mvn install                                                               # build and install the plugin
java -cp target/classes io.nativeffm.cpptoc.CppToC --help                 # each generator runs alone too (RecordGen, BuildSafeLib)
sh llm-context.sh [--with-headers] [projects...]                          # one file for an AI assistant: llm-context.md
sh collect-layout-report.sh build.log                                     # in a bindings project, after a failed layout check
```

`samples.sh` and `runtime.sh` run Maven on generated projects: offline they need the plugin and Maven's own plugins
in the local repository (`MVN_OPTS="-o -Dmaven.repo.local=/path/to/repo"`).

## Where to read more

| need | file |
|---|---|
| the plan for a change, the file map, playbooks, the tests | `.claude/skills/native-to-ffm-generator/SKILL.md` and its `references/` |
| how each stage works, the model format, review order, the design's trade-offs, what changed and why | `DESIGN.md` |
| what users see: parameters, generated API, exceptions, loading, troubleshooting | `README.md` |
| the three projects together, for someone new | the `README.md` one folder up (in the zip), if present |
