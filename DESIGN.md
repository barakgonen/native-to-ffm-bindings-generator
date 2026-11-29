# How it works

This is the maintainers' guide: what each part of the plugin does, the contract between the two generators, and
how to test a change. How to use the plugin is in `README.md`. For an AI agent (or a new maintainer) working on
the code, `AGENTS.md` is the short entry point, and `.claude/skills/native-to-ffm-generator/SKILL.md` the working
plan. The plugin is for Linux only: there is no Windows or macOS code, and none is to be added.

Two programs turn the provider headers into a Java API, CppToC and RecordGen. Both are plain Java with no
dependencies. The plugin's goal runs them with jextract between them.

```
src/main/java/io/nativeffm/maven/GenerateMojo.java   the goal: its parameters, and the five steps
src/main/java/io/nativeffm/cpptoc/                   CppToC (and BuildSafeLib, which compiles the safe wrapper)
src/main/java/io/nativeffm/recordgen/                RecordGen
src/main/java/io/nativeffm/elf/                      the provider library's dependencies: ElfFile (reads DT_NEEDED,
                                                     SONAME, RUNPATH, symbol versions), LoadOrder (finds them, orders
                                                     them, computes the oldest system they run on)
src/main/resources/io/nativeffm/                     copied into the output: cpptoc/safe_runtime.cpp, recordgen/template/
src/test/                                            golden.sh, exceptions.sh, their samples, cases and expected output
```

```
provider headers ──► CppToC ──► safe-wrapper/include/<header>.h      C views: what jextract reads
                                 safe-wrapper/include/<name>_safe.h   safe wrapper API: int safe_F(..., R *result)
                                 safe-wrapper/src/<name>_safe.cpp     safe wrapper: NULL checks, try/catch
                                 safe-wrapper/<name>_model.json       the model: everything RecordGen needs
                                       │
              jextract (<name>_safe.h) │  struct layouts, downcall methods
                                       ▼
                                  RecordGen ──► <basePackage>.api, .types, .runtime, .internal
```

The division of work: **CppToC is the only program that reads C or C++.** It writes the model, a JSON file
with the Java class of each header, every struct's field types, every enum and every function's parameters.
**RecordGen reads no C**: it takes the model, plus what only a C compiler knows (struct layouts: offsets,
sizes, alignment) from jextract's compiled output, by reflection.

## The goal (`GenerateMojo`)

`execute()` first checks that it runs on Linux, then `settings()` fills in every default and logs the result
(the four `provider headers:` / `provider library:` / `Java API:` / `safe wrapper:` lines): the only thing a
project must set is `providerDir` (or `providerIncludeDirs` and `providerLibraryDir`). The defaults, in one place:

| setting | default |
|---|---|
| include folders | `providerDir/include`, else `providerDir` |
| library folder | the first that exists: `providerDir/lib/linux-<arch>`, `providerDir/lib`, `providerDir` |
| library name | the `lib*.so` in the library folder that no other library there needs (`LoadOrder.topLibraries`; several: an error) |
| native libraries | what the provider library needs from its folder, each after what it needs, then it, then the safe wrapper library (`LoadOrder.resolve`) |
| headers | every header in the include folders, but `providerHeaderExcludes` |
| base package | groupId + library name, each part made a Java identifier (`defaultPackage`) |
| module | the base package; none with `generateModuleInfo` false |
| safe wrapper name / library | the library name / `<library>_safe` |
| folder variable | `<LIBRARY>_LIBRARY_DIR` (`RecordGen.defaultLibraryDirVariable`) |

A new parameter gets its default there too, and a line in README's parameter tables. Then the pipeline, in five
steps:

1. `CppToC.run(...)`: provider headers -> C views, safe wrapper source, model, in `safeWrapperDirectory`;
2. `BuildSafeLib.run(...)`: the safe wrapper -> its library, in `safeWrapperLibraryDir` (skipped when up to date);
   and the layout probe (`<name>_layouts.cpp`) -> a program, run once: `<name>_layouts.txt`, the C++ compiler's
   `sizeof`, `alignof` and offsets of every struct (a warning, not an error, if it cannot be built or run);
3. with `bundleNativeLibraries`, the libraries -> `target/generated-resources/native-to-ffm/<basePackage>/native/
   <platform>/`, each under its SONAME, with `libraries.txt` (their load order, the system floor, and the API id:
   a hash of the C views, which the generated loader compares with its own), and the `additionalFiles` ->
   `.../native/files/`, added to the project's resources;
4. jextract, as a process (it is a program of its own, with its own JDK): the safe wrapper header -> `<basePackage>.ffi`.
   Without `--library` (and without `--use-system-load-library`): the generated `NativeLibraryLoader` loads the
   libraries by their full path (from the folder in `libraryDirVariable`, the jar, or the paths they were generated
   at). `providerDefines` become `--define-macro`s, as they become `-D`s for the compiler;
5. `RecordGen.run(...)`: model + jextract output -> `<basePackage>.api`, `.types`, `.runtime` and `.internal` (and
   with `moduleName`, `module-info.java`, which exports the first three). With `--layouts`, it first compares
   jextract's struct layouts with the probe's and stops on a difference (raising a struct's alignment where C++
   aligns it more strictly). It rewrites jextract's `SymbolLookup.loaderLookup()` to `NativeLibraryLoader.SYMBOLS`,
   a lookup in the safe wrapper library alone: the loader lookup searches every library of the class loader, and
   another bindings jar's safe wrapper exports the same names;

Before the steps, the up-to-date check (`Fingerprint`): the inputs (configuration, plugin jar, JDK, jextract, the
C++ compiler `c++` resolves to, the contents of the headers, libraries and additional files) and the output folders (paths, sizes, times) are hashed
and compared with `target/native-to-ffm/generate-<id>.state`; when both match, the steps are skipped. Anything new
that changes the output must go into `inputs()`, or a build will wrongly skip. Either way, it adds both Java folders
to the project's sources (and, when bundling, the resources). The generators run inside Maven's JVM, and get the
goal's parameters as the same options they take on the command line (`<providerHeaders>` becomes `--headers`), so the
command line, the tests and the plugin share one option parser. Their summary and warnings go to Maven's log.
A failed step stops the build with its message (`--headers: nope.h is not in [...]`); the generated packages are
deleted and rewritten on every generation, so nothing stale is left behind. Only files the generator wrote are
deleted or overwritten (they start with its "Generated by" line): a hand-written file in a generated folder is
kept, with a warning, and RecordGen refuses to overwrite one.

Each generator also has a `main`, for running it alone: `java -cp target/classes io.nativeffm.cpptoc.CppToC --help`.

## Testing a change

```sh
JAVA=/path/to/jdk-25/bin/java JEXTRACT=/path/to/jextract src/test/golden.sh
JAVA=/path/to/jdk-25/bin/java src/test/exceptions.sh
JAVA=/path/to/jdk-25/bin/java JEXTRACT=/path/to/jextract src/test/samples.sh    # after mvn install
JAVA=/path/to/jdk-25/bin/java JEXTRACT=/path/to/jextract src/test/runtime.sh    # after mvn install
JAVA=/path/to/jdk-25/bin/java JEXTRACT=/path/to/jextract src/test/all.sh        # the four, in order
```

`golden.sh` compiles the generators, runs them (and jextract between them) on every sample and test header, and
compares everything they write with `src/test/expected/`: the C views, the safe wrapper files, the model, the Java classes and the
console output, and the C++ compiler's layouts (`layouts.txt`: each case's probe, compiled with `c++`). A change
that should not change the output must pass as is. For a change that should, run it
with `--update` and review the diff of `src/test/expected/` like code: it shows exactly what the change does to the
generated files. (The expected Java is from Linux x86-64.)

| case | input | what it covers |
|---|---|---|
| device-registry | `src/test/cases/device-registry` | a typical provider API: references, arrays, enums, strings, `void**`; `--module` |
| multi-header-all / -two | `src/test/samples/multi-header` | eight headers, subfolders, `--exclude` (an internal header), only the headers needed |
| matlab | `src/test/samples/matlab` | MATLAB Coder style: `rtwtypes.h` typedefs, namespaces, `double y[3]`, `coder::array` |
| cpp-features | `src/test/cases/cpp-features` | the C++ that real headers contain: classes, `enum class`, `constexpr`, overloads, macros |
| include-guards, c-enums, array-params, many-fields | `src/test/cases/*` | guards, every C enum form, array sizes, 40 fields (chunked code) |
| exceptions | `src/test/cases/exceptions` | `--exceptions` and `--exception-headers`: the mapping in `_safe.cpp` |
| layouts | `src/test/cases/layouts` | packed (three spellings), `alignas` on a struct and on a member, `#pragma pack`, bit-fields (opaque); the alignment raised in `LAYOUT` |
| layout-mismatch | `src/test/cases/layout-mismatch` | a define the probe's compiler gets and jextract does not (`PROBE_FLAGS`): RecordGen's error |
| missing-header, unknown-option | | the error messages |

`golden.sh` checks what the safe wrapper's code looks like; `exceptions.sh` checks what it does. It compiles
the exceptions case's provider and safe wrapper library, with and without the mapping, throws every kind of exception
through them (a `std::exception`, the provider's own classes, a string, a number, an unknown type) and compares
the status, type and message of each with `src/test/cases/exceptions/expected.txt`. It needs `c++`, `cc` and a
JDK 25 (`JAVA=...`).

`samples.sh` tests the goal itself, in real Maven: it runs it on the three sample projects with their minimal
configuration, compiles the output, checks the defaults the goal logged and the files it bundled, and the errors a
project gets with no `providerDir` or with two libraries in the provider folder. The dependencies sample (a
provider library that needs two more of the provider's libraries, with versioned SONAMEs and no rpath) is also run:
its jar and a small application, with the provider's folder renamed away and no `LD_LIBRARY_PATH`. The libraries
must load from the jar, in their order, and a failed load must give the same error twice. It needs the plugin installed
(`MVN`, `MVN_OPTS` for an offline repository).

`runtime.sh` runs generated bindings beyond one jar on one class path: two vendors' jars together (each API calls
its own safe wrapper), two versions of one vendor in two class loaders (the second fails with the reason), one
jar in two class loaders (both work), a provider with packed and aligned structs, an enum it extends, a define
in `providerDefines` and a 64 KB struct argument, the same define in `safeWrapperCompilerOptions` (the build must
stop), and a provider shipped as `libgamma.so.1` only, with its own libstdc++ (not bundled), regenerated with
`force` and a hand-written file in the generated folder (kept).

The four are scripts, not part of `mvn install`: they need jextract and a C compiler. Run `golden.sh` for every
change in `src/main`, the others when their part changed (`.claude/skills/native-to-ffm-generator/references/
testing.md` has the details).

## CppToC (`io/nativeffm/cpptoc/`)

Stages, in order (`CppToC.run`):

1. **Selection.read**: finds the bridged headers (`--headers`), then parses each one and every provider header
   it includes. Each header becomes a **Header**: its tokens (**Lexer**) and a list of *Items*, the pieces its C
   view will be rendered from. The parser has three passes over a header's tokens:
   - **Parser**: the top level, namespaces, `extern "C"`, functions and their parameters, constants.
   - **Preprocessor**: `#include`, `#define` (export macros), and `#if`. Conditions on `__cplusplus` are decided;
     the others are kept.
   - **TypeParser**: struct, class, union, enum, typedef and using. It also decides what makes a class opaque in
     C, and the field types for the model.

   What they find goes into the **Translation**, the run's shared state: macros, structs, enums, typedefs,
   constants and functions, as the classes in **Ast**.
2. **Resolver**: types through typedefs; names C needs (constants of structs, clashing `enum class` constants);
   forward declarations; each function's analysis and its wrapper name (overloads: `safe_area_2`).
3. **Selection.markNeeded**: of the included headers, which must be converted too (they define a name a
   converted header uses: `rtwtypes.h` for `real_T`).
4. Output:
   - **CView**: a header's C view. The Items are rendered in source order, so comments and layout are kept.
   - **SafeWrapper**: `_safe.h` and `_safe.cpp` (each wrapper also zeroes `errno` before the call and keeps it
     after, for `safe_last_errno()`). The C++ that does not depend on the headers is in
     `src/main/resources/io/nativeffm/cpptoc/safe_runtime.cpp`, a real C++ file the generated `.cpp` copies. Its `caught()` sorts an exception into
     mapped (`SAFE_CPP_EXCEPTION`: a `std::exception`, or a type from `--exceptions`, which SafeWrapper emits as
     the `SAFE_CATCH_MAPPED_EXCEPTIONS` catch clauses) and unmapped (`SAFE_UNKNOWN_EXCEPTION`: anything else,
     with its type, and its value for a string or a number).
   - **ModelWriter**: the model (**Json**).

Small pieces: **ConstEval** (integer constant expressions: array sizes, enum values, `constexpr`), **Words**
(keyword and standard-type lists), **HeaderPass** (short names for the three parser passes), **Fail** (an error
that stops the run). **BuildSafeLib** compiles the safe wrapper into a shared library linked to the provider's
(`c++ -shared -Wl,--no-undefined`, rpaths `$ORIGIN` and `$ORIGIN/<provider lib folder>`).

## The model (`<name>_model.json`)

The contract between the two programs. An excerpt (`src/test/expected/device-registry/c/device_registry_model.json`):

```json
"headers":   [{"file": "device_registry_types.h", "javaClass": "DeviceRegistryTypes",
               "types": ["Point", "Camera", "Lidar", "Radar", "Health"], "functions": [],
               "constants": {"REGISTRY_CAPACITY": 500, ...}}, ...],
"structs":   [{"name": "Lidar", "fields": [
               {"name": "origin", "type": "Point", "ptr": 1, "const": false, "char": false, "fn": false,
                "decl": "Point *origin"}, ...]}, ...],
"opaques":   [{"name": "Engine", "reason": "virtual functions"}, ...],      (from cpp-features: handles in Java)
"enums":     [{"name": "Health", "names": ["Health"], "constants": [{"name": "GREEN", "value": 0}, ...]}],
"probes":    ["Point", "Camera", "Lidar", "Radar"],
"functions": [{"safe": "safe_updateRegistry", "provider": "updateRegistry", "decl": "void updateRegistry(...)",
               "if": null, "result": null, "params": [
               {"name": "camera", "type": "Camera", "ptr": 1, "const": false, "char": false, "fn": false,
                "ref": true, "byValue": false, "array": null},
               {"name": "cameras", "type": "Camera", "ptr": 1, ..., "ref": false, "byValue": false, "array": 500}, ...]}]
```

A parameter's type is as the safe wrapper header declares it (a reference is a pointer). `ref` and `byValue` say how
the provider declares it. `array` is the element count of an array parameter (`-1` if unknown). `char` means
the base type is `char`, also through typedefs (MATLAB's `char_T`). `if` is the `#if` the function is declared
under: jextract leaves out what that condition excludes on its platform.

## RecordGen (`io/nativeffm/recordgen/`)

`RecordGen.run`, in order:

1. **Model**: reads the model (**Json**).
2. **Jextract**: compiles jextract's output in a temporary folder, with the library loading taken out, and reads
   it by reflection: struct layouts, typedef classes, the downcall methods, primitive layouts (`C_INT`, `real_T`).
3. **Types**: the Java view of each struct (layout + model fields → Java types: primitives, enums, `String`,
   `List`, nested records, `Pointer`, handles, `MemorySegment`) and each enum; naming (`snake_case` → `camelCase`).
4. **Api**: each wrapper function as a Java method. How a parameter is passed (`ParamKind`) follows from its type in
   the model: `Camera&` → `Camera`, `Camera*` → `Camera` + an overload with `Ref<Camera>`, an array → `NativeArray`,
   `const char*` → `String`, `int*` → `Ref<Integer>`. The methods are grouped into one class per `javaClass`.
5. Output:
   - **RecordWriter**: a value class per struct: getters `getX()`, a builder, reading and writing native memory.
     Its `CHUNK` constant splits the per-field code of big structs.
   - **EnumWriter**: a Java enum per C enum.
   - **HandleWriter**: a handle class per opaque type (the model's `opaques`): a typed address, so the API takes
     an `Engine` where C has `Engine *`, never a bare `MemorySegment`.
   - **CallbackWriter**: a functional interface per callback type (`allocate(fn, arena)` for a kept one), and
     `.internal.Callbacks`, the upcall stubs: they convert C's arguments, call the Java function, convert its
     result, and catch what it throws (an exception that leaves an upcall ends the JVM).
   - **ApiWriter**: the API classes.
   - The classes the generated code uses, copied from `src/main/resources/io/nativeffm/recordgen/template/` with
     the package replaced. They are ordinary Java: review them as such.
     - `template/runtime/` -> `<basePackage>.runtime`, public: `NativeArray`, `Ref`, `NativeRecord`, `NativeEnum`,
       `SafeWrapper` (the error handler; loading and checking on demand), the error types `SafeError`,
       `SafeException` and `SafeErrorHandler`, and `AdditionalFiles`.
     - `template/internal/` -> `<basePackage>.internal`, public for the generated packages but not exported by
       `module-info.java`: `RecordSupport` (reading and writing fields, the scratch arena), `SafeCalls` (`ready()`,
       which every API method calls first: the libraries loaded and the struct layouts checked, once; and `fail()`,
       which turns a status into a `SafeError`; RecordGen fills in one `checkLayout` per struct) and
       `NativeLibraryLoader` (RecordGen fills in the library file names in load order, the folder variable, the
       additional files and, without bundling, their paths).

   Loading is lazy and once, and a failed automatic load is remembered: `beforeFirstCall()` and `ready()` keep a
   volatile flag and the first error, so a failed load is the same `UnsatisfiedLinkError` on every call, never an
   `ExceptionInInitializerError` (no API class loads anything in a static initializer). Automatic loading is on
   unless the API was generated with `--auto-load false` (`autoLoadNativeLibraries`), and
   `-D<base>.autoLoadNativeLibraries` overrides that at run time; when it is off, `beforeFirstCall()` throws an
   `IllegalStateException` until the application calls `NativeLibraries.load()` or `load(folder)` (the public face
   of the loader, in `.runtime`), whose failures are not remembered. The jar's libraries are
   copied into `native-to-ffm-<pid>-<random>/`, which holds a lock on `.native-to-ffm.lock` while the JVM runs; the
   next extraction deletes folders whose lock is free and that are older than a minute.

   A struct or enum named like one of these classes, or like a class the generated code uses unqualified
   (`Arena`, `MemorySegment`, `String`, `List`, ...), gets a `Struct` or `Enum` suffix, with a warning.

## Design decisions and trade-offs

An architecture review of the whole plugin: what the design is for, what it buys, and what it pays for it.

### What it gets right

* **One input, no glue code.** Headers and a `.so`, as the provider ships them, become a jar an application uses
  like any other. A project sets `providerDir` (and the array parameters C++ cannot express); every other choice
  has a default, and the build log shows what each default became.
* **Faults stay native-side.** Every provider call goes through the safe wrapper: no C++ exception, and no NULL
  where C++ takes a reference, reaches the JVM. What happens instead is a policy (`SafeErrorHandler`), not a crash.
* **A self-contained artifact.** The jar carries the provider library, the libraries it needs (found from their
  ELF entries, not listed by hand), the safe wrapper library and configuration files. The loader loads them in
  dependency order, by full path, lazily and once. It needs no `LD_LIBRARY_PATH`, cleans up after crashed JVMs,
  and can be handed to the application (`autoLoadNativeLibraries`).
* **A small public surface.** The generated module exports `.api`, `.types` and `.runtime`; jextract's bindings
  and the plumbing stay inside, so they can change with every generation.
* **No supply chain.** One jar, nothing to resolve, nothing executed but the C++ compiler and jextract. The ELF
  reading is plain Java, so `ldd` or `readelf` are not needed. It works in an air-gapped network as it is.
* **Verifiable.** The golden test diffs every generated file; the exceptions test runs the safe wrapper; the
  samples test runs the goal in Maven and an application from its jar; at run time the layout check stops a
  header/library mismatch before the first call.
* **Clear seams.** Only CppToC reads C++, RecordGen reads only the model and jextract's classes, and the model is the
  contract between them. Each generator runs alone, and `AGENTS.md` and the skill give an agent the map.

### What it pays, and why

| trade-off | why it is accepted | what limits the cost |
|---|---|---|
| A C++ parser of its own, not libclang | libclang from Java needs native code or a process per header: the plugin would no longer be one jar | what it cannot translate (templates, `std::` types, operators) is skipped with a warning that names the line; `providerHeaderExcludes`; golden cases for real headers (MATLAB, `nasty.hpp`) |
| A C++ compiler and jextract on the build machine | the safe wrapper must be compiled with the provider's C++ ABI, and FFM needs jextract's layouts | the build is the only place that needs them; the application needs a JDK |
| The build machine sets the oldest system the jar runs on (glibc, libstdc++) | a natively compiled library always does | the floor is computed and logged, kept in `libraries.txt`, and named in the error a too-old system gets: build on the oldest target |
| One architecture per jar | the safe wrapper is compiled for the build machine | the jar layout has a folder per platform, and each `libraries.txt` carries the API id: jars built per architecture can be merged |
| One version of a native library per process | the dynamic linker matches DT_NEEDED entries by name, process-wide, whatever the class loader | the loader detects a second version (by content, from `/proc/self/maps`) and fails with the reason, instead of letting it call the first one's code |
| The libraries are copied out of the jar at every JVM start | `System.load` needs a file; a shared cache would need invalidation and cross-process locking | private folder per JVM, abandoned ones deleted; `-Dnative-to-ffm.extract.dir`; `<LIB>_LIBRARY_DIR` for images that ship them extracted |
| Native notions in the API where the C API has them: `NativeArray` (an `Arena`'s lifetime), `MemorySegment` for `void*`, `Ref` for in/out | hiding them means copying every array or guessing who owns memory, which the C++ signature does not say | value classes, `String`, Java arrays and enums everywhere the C++ type allows; per-call scratch memory for the rest |
| Hiding `.ffi` needs the module path | Java has no package privacy between packages; only modules enforce it | documented; the application should be a module |
| Tests are scripts, not part of `mvn install` | they need jextract and a compiler, which are not on Maven Central | `src/test/all.sh` runs them all; CI calls it |
| The API adds no locking | the provider defines its own thread-safety; a lock would serialize providers that are thread-safe | documented in README "Deploying" |

### Changed by the final review

* **Virtual threads.** The argument memory was a 16 KB buffer per thread, which with virtual threads became one
  per task: native memory that only the garbage collector frees, which does not see it. Virtual threads now borrow
  from a small pool. With 200,000 virtual-thread calls, the process grew by about 470 MB before and by about 57 MB
  after, which is the heap.
* **Unchanged builds.** The goal regenerated everything on every build (about 4 s for the fruit store, much more
  for big providers) and rewrote every file, so the IDE and the compiler redid their work. It now fingerprints
  its inputs and outputs (`Fingerprint`) and skips generation when they are unchanged: 1.5 s, which is Maven
  itself, and no rewritten files.
* **The oldest system the jar runs on** was invisible until a deployment failed. It is now read from the
  libraries' symbol versions (DT_VERNEED), logged, written into `libraries.txt`, and named in the error.
* **A jar mixed from two builds** (its `libraries.txt` against its classes) is a clear error, not half a load.
* **Dependencies the provider ships in another folder** can be found (`providerLibrarySearchDirs`), and the
  warning for a missing one says so.
* **Loader robustness.** Locks are best effort (some network file systems have none), the earlier folder's lock is
  kept when a load is retried, and `load(folder)` from the folder already in use does nothing.

### Changed by the architecture review (phase 1: correctness, no API change)

A second review, as an FFM API designer, found what the first did not; these are fixed, each with a test:

* **Symbol isolation.** jextract's bindings looked functions up with `SymbolLookup.loaderLookup()`, which searches
  every library the class loader loaded: two vendors' jars on one class path both export `safe_last_error_type`,
  and one API could call the other's. They now look up in their own safe wrapper library only
  (`NativeLibraryLoader.SYMBOLS`, a `libraryLookup` of that file). Test: `runtime.sh`, two vendors.
* **Two versions in one process.** A second class loader with another version of the same provider got the first
  one's library from the dynamic linker, silently. The loader now compares, by content, every library it is about
  to load with what `/proc/self/maps` shows loaded under that name, and fails with the reason (a system library
  that matches a bundled dependency by name is a warning). Test: `runtime.sh`, two versions, one jar twice.
* **Cleanup and locks across class loaders.** Deleting abandoned extraction folders opened and closed the lock
  files of this JVM's other class loaders, which releases their POSIX locks. Folders of this process are skipped.
* **Large arguments.** Arguments past the 16 KB scratch buffer went to an arena that was never closed on virtual
  threads' pooled buffers; the overflow arena is now closed when the call's memory is released. Test: `runtime.sh`,
  64 KB argument, memory flat.
* **Layouts the C view lost.** `alignas` and struct-level `__attribute__((packed/aligned))` were dropped from the C
  views, and bit-fields were silently left out of the Java classes (writing such a struct zeroed them). The C views
  now keep the layout attributes, bit-field structs are opaque, and the build compares jextract's layouts with the
  C++ compiler's (`<name>_layouts.cpp`), raising an alignment jextract cannot express. Tests: golden `layouts`,
  `layout-mismatch`; `runtime.sh`, wire.
* **Defines and compiler options.** `providerDefines` (to jextract and the compiler) and
  `safeWrapperCompilerOptions` (the compiler only, after the defaults) are parameters; the layout check catches a
  define given to one side only. The compiler `c++` resolves to is part of the up-to-date fingerprint.
* **The provider's own libstdc++** (or libc, libgcc_s, ...) is never bundled: one C++ runtime per process. A
  provider shipped as `libfoo.so.1` without the `libfoo.so` link is found and linked (`-l:libfoo.so.1`).
* **Hand-written files** in a generated folder are kept (with a warning), not deleted, and never overwritten.
* **Unknown enum values.** A struct field with a C value the Java enum has no constant for read as `null` and was
  written back as 0. Records now keep the value (`getXValue()`, builder `xValue(int)`): a struct passed through
  Java is unchanged.
* **Merged multi-architecture jars.** The check that a jar's `libraries.txt` matches its classes compared the whole
  library list, which may differ by architecture. It now compares the API id (a hash of the C views) and the
  provider and safe wrapper libraries.
* **Load errors** name the cause: native access not enabled (`IllegalCallerException` under
  `--illegal-native-access=deny`), a `noexec` extraction folder, a missing library, an old system.

### Changed by the architecture review (phase 2: the generated API)

* **Typed handles for opaque types.** A pointer to a type Java cannot see into (virtual functions, bit-fields,
  ...) was a bare `MemorySegment`, so any pointer could be passed for any other. Each opaque type now has a
  handle class in `.types` (`Engine`, `NativeHandle`): parameters, results, `Engine **` outputs (`Ref<Engine>`)
  and struct fields are typed. A handle does not own its object: the provider's functions free it, as in C++.
* **Optional outputs.** A C API often takes `NULL` for an output the caller does not want; the generated API had
  no way to pass it. `Ref.none()` passes `NULL` for a pointer output. A `null` Ref still throws before the call
  (a mistake must not reach C as `NULL`), and so does `Ref.none()` for a C++ reference.
* **errno.** A provider that reports errors through `errno` could not be used: the JVM may change `errno` between
  the call and Java reading it. Each wrapper now zeroes it before the call and keeps it right after
  (`safe_last_errno()`, `SafeWrapper.lastErrno()`).

* **Typed callbacks.** A function pointer parameter was a `MemorySegment`: the application had to make an upcall
  stub with jextract's classes, convert every argument by hand, and an exception thrown in it ended the JVM.
  CppToC now puts the signature in the model (`sig`), and RecordGen makes a functional interface with Java
  types (a typedef's in `.types`, shared; one declared in place nested in its API class) and two overloads: a
  lambda, whose stub lives for the call (a confined arena; any thread may call it), and a `NativeCallback`
  allocated in the caller's arena, for a provider that keeps it. The stubs (`.internal.Callbacks`) catch every
  exception: the call's first is rethrown when it returns, a kept callback's goes to the uncaught exception
  handler.

* **Pointer fields.** A `Point *origin` field was read by copying the `Point` (a dangling or uninitialized
  pointer crashed the JVM on any read of the struct, and a pointer to the struct's own type had to stay a
  `MemorySegment`), and written by allocating a new `Point` (in the call's scratch memory, or the array's arena),
  so C++ got a different address back: what it kept pointing into its own memory now pointed into Java's. It is
  now a `Pointer<Point>`: the address, read when asked, written back as it is. Java's own pointees go where the
  caller says (`point.toPointer(arena)`), and writing a struct allocates nothing, so the API's per-array pointee
  allocators are gone.

Tests: `runtime.sh` (wire: handles in, out and in a struct field, `Ref.none()`, a null Ref, errno, callbacks with
a struct, an enum and a string, an exception, a provider thread, a listener the provider keeps, 20,000 calls,
an invalid pointer field read without a crash, the provider's own pointer kept by address, a pointee in the
caller's arena, read and write through), golden `cpp-features` (handles for every opaque class, `Callback` and
`NastyApi.WithCallbackCb`, `Node.next` a `Pointer<Node>`); banana-app (its `Banana.origin`, kept by the library:
`FruitStore.keep`).

### Next steps worth having (not done)

Value classes whose layouts do not need jextract's classes initialized (a struct whose jextract class fails to
initialize becomes a handle today, with a warning).
Phase 3 (the workflow): Maven unit tests of the goal, a `verify` goal, a CI image with jextract and a compiler.
And:


* A content-addressed extraction cache, for providers whose libraries are hundreds of megabytes, and hashes in
  `libraries.txt`.
* A goal that assembles one multi-architecture jar from per-architecture builds (merging works; it is by hand).
* Overloads that take `List<Camera>` and copy, for callers who prefer convenience to zero-copy arrays.
* A Maven profile that runs `all.sh`, for builds that have jextract and a compiler.

## Reading order for a review

1. `README.md`, this file, then `src/test/expected/device-registry/`: what comes out for a typical provider.
2. `GenerateMojo.java`, then `CppToC.java` and `RecordGen.java`: the `run` methods are the outline.
3. The model's two sides: `cpptoc/ModelWriter.java` and `recordgen/Model.java`.
4. The parts you care about. The parser (`Parser`, `TypeParser`, `Preprocessor`) is the largest part, because C++
   headers are varied. `src/test/cases/cpp-features/include/nasty.hpp` shows what it handles.

## Limits

- What has no C form is skipped with a warning, and the warning gives the header line: templates (MATLAB's
  `coder::array`), operators, member functions, `std::` types, rvalue references.
- Classes with virtual functions, base classes or private data are opaque: Java gets them as pointers only, and so
  are structs with bit-fields.
- One version of a native library per process (see the trade-offs): two versions of the same bindings cannot
  run side by side in one JVM.
- jextract built with libclang 18 writes Java that does not compile for a *named* anonymous struct member
  (`struct { short a, b; } pair;`). Official jextract builds handle it, and RecordGen turns it into a nested class.
