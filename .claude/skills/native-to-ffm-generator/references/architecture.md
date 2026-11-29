# Architecture: files, stages, contracts

`DESIGN.md` explains each stage in prose. This file is the map: what every file does, and the contracts between
the parts.

## Repository

```
pom.xml                    packaging maven-plugin; only provided deps (enforcer bannedDependencies); Java 25, Maven 3.9
install-offline.sh         installs the plugin jar + POM into a Maven repository folder, without Maven (air-gapped)
AGENTS.md, CLAUDE.md       entry points for agents; .claude/skills/native-to-ffm-generator/ is this skill
README.md                  user documentation (parameters, generated API, exceptions, loading, air-gapped)
DESIGN.md                  maintainer documentation (stages, model, tests, review order, limits)
src/main/java/io/nativeffm/
  maven/                   the goal
  cpptoc/                  CppToC (C++ headers -> C views, safe wrapper, model) and BuildSafeLib
  recordgen/               RecordGen (model + jextract output -> Java API)
  elf/                     the provider library's dependencies (ELF DT_NEEDED), found and ordered for bundling
src/main/resources/io/nativeffm/
  cpptoc/safe_runtime.cpp  C++ copied into every generated <n>_safe.cpp (below its marker line)
  recordgen/template/      Java copied into the generated packages (runtime/ -> .runtime, internal/ -> .internal)
src/test/
  golden.sh, exceptions.sh, samples.sh, runtime.sh, all.sh, generators.sh (shared by the first two: compiles the generators)
  runtime/                 runtime.sh's inputs: wire/ (a provider with layouts and enums to keep), app/ (the applications)
  cases/<case>/include/    test headers (device-registry is the main one; cpp-features has the hard C++)
  samples/matlab, samples/multi-header, samples/dependencies   projects of their own that use the plugin (minimal
                           configuration); dependencies has three provider libraries and an application (app/)
  expected/<case>/         golden output: c/ (C views, safe wrapper, model), java/gen/, cpptoc.log, recordgen.log
```

## Source files

### maven/
| file | does |
|---|---|
| `Fingerprint.java` | the up-to-date check: SHA-256 over inputs (by content) and outputs (path, size, time); `State` reads and writes `target/native-to-ffm/generate-<id>.state`; `ofApi(cViews)`: the API id (16 hex digits, path-independent) |
| `GenerateMojo.java` | the goal: `inputs()` / `outputDirs()` for the up-to-date check, `generate()` (the 5 steps), `logSystemFloor()`; parameters (grouped: what a project sets / optional provider / Java and jar / safe wrapper / tools), `settings()` (every default, the checks, the log lines, `LoadOrder.resolve` for the native libraries), the 5 steps, `bundle()` (each library under its SONAME, `libraries.txt`), `additionalFiles()`, `findLibrary()`, `defaultPackage()`, `platform()` |

### elf/ (reads the provider's libraries, never runs them)
| file | does |
|---|---|
| `ElfFile.java` | reads an ELF shared library's dynamic section: SONAME, DT_NEEDED (in order), RUNPATH/RPATH, machine, class, symbol versions needed (DT_VERNEED); `jvmMachine()` |
| `LoadOrder.java` | `resolve(roots, searchDirs, machine)`: each DT_NEEDED found in the library's `$ORIGIN` RUNPATH or the provider's folder, recursively; post-order = load order; the rest is the system's; warnings (no SONAME, missing system library). `minimumSystem()`/`summarize()`: the oldest system they run on (GLIBC_2.34...). `topLibraries(dir)`: the provider library = what nothing else there needs. `main`: a command line tool |
| `SystemLibraries.java` | this machine's library folders (`/etc/ld.so.conf`, the defaults): only to warn about a missing system library |

### cpptoc/ (the only code that reads C or C++)
| file | does |
|---|---|
| `CppToC.java` | entry point and option parsing (`run(args, info, warn)`, `--help`); runs the stages; returns `Result` (paths) |
| `Translation.java` | one run's state: options, headers, everything defined, lookups shared by the stages |
| `Selection.java` | which headers: bridged (`--headers` or all but `--exclude`), included ones, which must be converted to C |
| `Lexer.java` | tokens, comments and directives included (the C view is rendered from the original text) |
| `Header.java` | one header: tokens, position, the Items its C view is rendered from |
| `HeaderPass.java` | base class of the three passes: token helpers |
| `Parser.java` | top level: namespaces, `extern "C"`, functions and parameters, variables (constants become `#define`s) |
| `Preprocessor.java` | include guards, `#include`, `#define` (export macros, `extern "C"` macros), `#if` (`__cplusplus` decided, the rest kept) |
| `TypeParser.java` | struct/class/union, enum/enum class, typedef/using; what makes a class opaque in C (bit-fields too); field types for the model; `layoutAttributes()`: packed / aligned(N) / alignas(N) on a struct, for the C view |
| `Ast.java` | the parsed things: macros, structs, enums, constants, typedefs, functions, with token positions |
| `Resolver.java` | after parsing: typedef resolution, C names, forward declarations, wrapper names (`safe_f_2` for overloads) |
| `ConstEval.java` | integer constant expressions (array sizes, enum values, `constexpr`) |
| `CView.java` | renders a header's C view: references -> pointers, namespaces gone, enum class -> C enum, a struct's layout attributes as one `__attribute__((...))` after `struct` |
| `SafeWrapper.java` | writes `<n>_safe.h` and `<n>_safe.cpp`: `int safe_F(..., R *result)`, NULL checks, try/catch, exception mapping; `layouts()`: `<n>_layouts.cpp`, the probe program (sizeof/alignof/offsetof; sizeof/alignof only for structs with `#if` inside) |
| `ModelWriter.java` | writes `<n>_model.json` (`opaques`: the types Java gets as handles; `sig`: a function pointer parameter's signature, `signature()` / `typedefSignature()`) |
| `Json.java` | minimal JSON writer |
| `Words.java` | keyword, type-word, attribute and calling-convention lists |
| `Fail.java` | an error that stops the run with a message |
| `BuildSafeLib.java` | `c++ -std=c++17 -O2 -fPIC -shared -Wl,--no-undefined`, rpaths `$ORIGIN/<rel>` and `$ORIGIN`, `-l:<file>`; skips when up to date (stamp `lib<x>_safe.so.command`, with the compiler `resolve()`d); `--layouts`: compiles and runs the probe into `<n>_layouts.txt` (`layoutsFile()`), a warning if it cannot |

### recordgen/ (reads the model and jextract's compiled classes, never C)
| file | does |
|---|---|
| `RecordGen.java` | entry point, options, the steps; `RUNTIME`/`INTERNAL` template lists, `RESERVED` names (a struct named like one gets a `Struct` suffix); writes SafeCalls and NativeLibraries from their templates; `moduleInfo()`; `defaultLibraryDirVariable()`; `checkLayouts()` (`--layouts`); `bindSymbolLookup()` (the ffi's lookup -> `NativeLibraryLoader.SYMBOLS`); `write()` refuses to overwrite a file it did not generate (`generated()`) |
| `Model.java` | reads `<n>_model.json` into records (the other side of `ModelWriter`) |
| `Json.java` | minimal JSON parser |
| `Jextract.java` | compiles jextract's output in a temp folder (loading stripped) and reads it by reflection: layouts, downcall methods, primitive layout constants, function pointer classes (`fnPtrs`: `Callback`, `safe_f$cb`) |
| `Types.java` | the Java view of structs and enums: field Java types (`Ptr`: `Pointer<S>`, `Handle`), names (`snake_case` -> `camelCase`), nesting; handles and callbacks |
| `Api.java` | each wrapper function as a Java method: a `ParamKind` per parameter (PASS, ENUM, STRUCT_PTR, STRUCT_CONST_PTR, STRUCT_ARRAY, STRING, PRIM_REF, PTR_REF, PRIM_ARRAY, HANDLE, HANDLE_REF, CALLBACK: `callback()` builds its `CallbackInfo`) and a `RetKind` for the result; `reference`: a C++ reference (never null), else a null `Ref` passes NULL |
| `ApiWriter.java` | writes the API classes: constants, methods, argument conversion, `SafeCalls.fail(status, "fn")` |
| `RecordWriter.java` | writes the value classes: getters, builder, `LAYOUT`, read/write, `allocateArray`; `CHUNK` splits big structs; enum fields keep their C value too (`x$value`, `getXValue()`, builder `xValue(int)`) |
| `EnumWriter.java` | writes Java enums |
| `CallbackWriter.java` | writes the callback interfaces (a typedef's in `.types`, one declared in place nested in its API class; `allocate(fn, arena)` -> `NativeCallback`) and `.internal.Callbacks` (the upcall stubs: conversions, every exception caught and handed to `RecordSupport.Upcalls`) |
| `HandleWriter.java` | writes the handle class of an opaque type (the model's `opaques`, and structs jextract's output lacks): `of(address)`, `address()`, equality by address |
| `GenException.java` | an error that stops the run |

### Templates (`src/main/resources/io/nativeffm/recordgen/template/`)
Line 1 of each (`// RecordGen template: ...`) is dropped; the package `io.nativeffm.recordgen.template` is replaced
by the base package.

| file | -> | notes |
|---|---|---|
| `runtime/NativeArray.java` | `.runtime` | C array of structs in an Arena: `get`/`set`/`clear`/`toList`/iteration, `segment()`; `Reader` interface |
| `runtime/Ref.java` | `.runtime` | in/out holder for pointer parameters |
| `runtime/NativeRecord.java`, `NativeEnum.java`, `NativeHandle.java` | `.runtime` | interfaces of the value classes, enums and handles (`NativeHandle.addressOf`) |
| `runtime/NativeCallback.java` | `.runtime` | a callback with a stub in the caller's arena, for providers that keep it |
| `runtime/Pointer.java` | `.runtime` | a struct pointer field: the address, `get()` / `set()` when asked, equal by address; made by `S.pointer(address)` and `s.toPointer(allocator)` |
| `runtime/SafeWrapper.java` | `.runtime` | the error handler (global, per thread scope), `verifyLayouts()` |
| `runtime/SafeError.java`, `SafeException.java`, `SafeErrorHandler.java` | `.runtime` | what a failed call reports |
| `runtime/AdditionalFiles.java` | `.runtime` | `names()`, `path(name)`: delegates to NativeLibraryLoader |
| `runtime/NativeLibraries.java` | `.runtime` | the loader's public face: `load()`, `load(folder)`, `isLoaded()`, `isAutoLoad()`, `names()`, `source()`, `autoLoadProperty()` |
| `internal/RecordSupport.java` | `.internal` | field access, strings, lists, scratch memory (`Scratch`: per platform thread; a small shared pool for virtual threads; past 16 KB, an overflow arena closed when the call's memory is released) |
| `internal/SafeCalls.java` | `.internal` | `ready()`, the first line of every API method: libraries loaded + layouts checked, once, failure remembered; `fail()` -> error handler. Placeholder: `// checkLayout(...)` |
| `internal/NativeLibraryLoader.java` | `.internal` | `beforeFirstCall()`: loads if automatic loading is on (`/*AUTO_LOAD*/` default, `-D<base>.autoLoadNativeLibraries` overrides), else requires `load()`; lazy, once, thread-safe; from the variable folder -> the jar (extracted to a locked private folder; abandoned ones deleted) -> generation paths; `System.load` in `LIBRARIES` order, after `checkNotLoadedElsewhere()` (one version per process, from `/proc/self/maps`); `SYMBOLS`: the lookup jextract's bindings use (the safe wrapper library alone); `bundledApiId()` vs `API_ID`; `-Dnative-to-ffm.verbose`. Placeholders: `/*LIBRARIES*/`, `/*VARIABLE*/""`, `/*API_ID*/""`, `/*AUTO_LOAD*/true`, `/*GENERATION_PATHS*/`, `/*FILES*/`, `/*GENERATION_FILES*/` |

## Contracts

**Goal -> generators.** The goal calls `CppToC.run`, `BuildSafeLib.run` and `RecordGen.run` with the same
options their command lines take (`args(...)` in GenerateMojo). A feature reachable from Maven is reachable from
the command line too, and the golden test uses the command line.

**CppToC -> RecordGen: the model** (`<n>_model.json`; format and example in DESIGN.md "The model"): `headers`
(file, javaClass, types, functions, constants), `structs` (fields: type, ptr, const, char, fn, decl), `enums`,
`probes` (structs whose layout the safe wrapper reports), `functions` (safe name, provider name, decl, `if`,
result, params with ref/byValue/array). Change `ModelWriter` and `Model` together.

**CppToC -> jextract.** jextract reads only `<n>_safe.h` (which includes the C views). Everything it must see is
C: no references, no namespaces, no C++ linkage. It gets `providerDefines` as `--define-macro`, as the compiler
gets them as `-D`.

**CppToC -> BuildSafeLib -> RecordGen: the layouts.** `<n>_layouts.cpp` prints one line per struct,
`<C name> size=<n> align=<n> <field>=<offset> ...` (no fields for a struct with `#if` inside), into
`<n>_layouts.txt`; RecordGen `--layouts` reads it. The C names are the model's `probes`, plus those structs.

**The safe wrapper ABI.** `int safe_F(<params>, R *result)` returns `SAFE_OK` (0), `SAFE_NULL_ARGUMENT` (1),
`SAFE_CPP_EXCEPTION` (2) or `SAFE_UNKNOWN_EXCEPTION` (3); details per thread via `safe_last_error_function/type/message()`;
`safe_last_errno()`: errno as the provider function left it (each wrapper zeroes it before the call); layouts via
`safe_layout_<Struct>()`. `SafeError` in Java mirrors the codes.

**The jar layout.** `<base path>/native/linux-<arch>/` with the libraries, each under its SONAME (the name the
libraries that need it use), and `libraries.txt` (load order: each after the ones it needs, the safe wrapper's
last; one file name per line, `#` comments, among them `# api <id>`, which the loader compares with its
`API_ID`); `<base path>/native/files/` with the additional files.
`GenerateMojo.platform()` and `NativeLibraryLoader.platform()` must give the same name. RecordGen's `--libraries`
takes the same file names, in the same order.

**Why the load order works.** glibc matches a DT_NEEDED entry against the libraries already loaded, by name or by
SONAME. Loading each dependency first, by full path, makes it the one the next library gets: no search, no
`LD_LIBRARY_PATH`. A dependency without a SONAME cannot be matched that way (LoadOrder warns).
