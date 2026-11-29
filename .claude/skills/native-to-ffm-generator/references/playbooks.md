# Playbooks: the usual changes, step by step

Each playbook lists the files in the order to change them, and the test that proves the change. After any of
them: SKILL.md step 6 ("Done when").

## Add a Maven parameter

1. `GenerateMojo.java`: a field with `@Parameter` in the group it belongs to (provider / Java and jar / safe
   wrapper / tools). Its Javadoc ends with `Default: ...`; that text is also what `mvn help:describe` shows.
   Never `required = true`: a project must keep building with only `providerDir` set.
2. If its default is derived (from the provider, the project, another parameter): compute it in `settings()`, add
   it to the `Settings` record, and mention it in the log line it belongs to when a user would want to see it.
3. If a generator needs it: add a command-line option to that generator (`CppToC.run`, `RecordGen.run` or
   `BuildSafeLib.run`: the `switch` over the options, the `USAGE` string, the class Javadoc's usage block), and
   pass it in `execute()` through `args(...)` (a `null` leaves the option out).
4. If it changes the output, add it to `GenerateMojo.inputs()` (the up-to-date check's fingerprint): a new
   input file goes in with `addFile`/`addTree`, a value with `add`. Forgetting it makes builds skip a needed
   regeneration.
5. Tests: if it changes generated files, use it in a golden case (`golden.sh`: a `case_` option, or the
   `MODULE=`/`FILES=` prefix pattern for RecordGen options); if it has a default, add an `expect` to `samples.sh`.
6. Docs: a row in the right table of README "Parameters" (name, default, what it does); the defaults table in
   DESIGN.md "The goal" if its default is derived; `references/architecture.md` if a file's role changed.

## Change a default

1. `GenerateMojo.settings()` (and the parameter's Javadoc `Default:`).
2. `samples.sh` expectations, the sample READMEs if they name the result, README's parameter table and quick start
   log excerpt, DESIGN.md's defaults table.
3. Think about existing users: a changed default changes their package names, file names or jar layout. Say so in
   the change description.

## Support a C++ construct the parser does not handle

1. Reproduce: add the smallest declaration that shows it to `src/test/cases/cpp-features/include/nasty.hpp` (or a
   new case), run `golden.sh`, and look at `target/golden/cpp-features/` (cpptoc.log, c/include/nasty.h).
2. Find the pass: a declaration at file level -> `Parser`; struct/enum/typedef -> `TypeParser`; `#define`, `#if`,
   `#include` -> `Preprocessor`; how it is printed in C -> `CView`; a name or type decision that needs every
   header -> `Resolver`.
3. If it cannot be expressed in C, skip it with a warning that gives the header line (`warn` in the pass), like
   templates and operators: never fail the whole run for one declaration.
4. If RecordGen needs to know about it: the model (next playbook).
5. `golden.sh --update`, review, and the Limits list in DESIGN.md if something is still skipped.
6. If it can change a struct's layout (an attribute, a pragma, a define), the C view must keep it: a layout the
   C view loses is caught by the layout probe (golden's `layouts.txt` and RecordGen's error), never by Java
   reading wrong bytes. Add it to `src/test/cases/layouts/include/wire.hpp`; what Java cannot read or write
   exactly makes the struct opaque (`s.opaque = "..."` in `TypeParser`).

## Change the model (what CppToC tells RecordGen)

1. `cpptoc/ModelWriter.java` writes it; `recordgen/Model.java` reads it: change both in the same commit.
2. Use it in RecordGen (`Types`, `Api`, the writers).
3. `golden.sh --update`: every `expected/*/c/*_model.json` changes; review that only the new field changed.
4. DESIGN.md "The model": the excerpt and the field descriptions.

## Change how a C type maps to Java, or how a parameter is passed

1. Field types: `recordgen/Types.java` (and `Jextract.java` for layout constants). Parameters and results:
   `Api.java` (`ParamKind`, `RetKind`), then the code `ApiWriter.java` writes for that kind.
2. Look at `expected/device-registry/java/gen/api/RegistryApi.java` before and after: it has every kind.
3. README "What Java gets" (the mapping table).

## Change the generated Java runtime

1. Edit the template in `src/main/resources/io/nativeffm/recordgen/template/runtime/` or `internal/`. It is plain
   Java in package `io.nativeffm.recordgen.template.*`, replaced by the base package: keep it compiling as is.
2. A new template file: add its name to `RUNTIME` or `INTERNAL` in `RecordGen.java` (and to `RESERVED`, so a
   provider struct of that name is renamed). A template with placeholders is written by a filler in `RecordGen`
   (see `NativeLibraryLoader`, `SafeCalls`): placeholders are comments like `/*FILES*/`, replaced verbatim.
3. Only `.api`, `.types` and `.runtime` are exported (`RecordGen.moduleInfo()`): API for users goes into
   `runtime/`, plumbing into `internal/`.
4. `golden.sh --update`: the runtime classes are kept only in `expected/device-registry/` (the other cases drop
   them); `internal/NativeLibraryLoader.java` and `SafeCalls.java` are in every case.

## Change the safe wrapper's C++

1. Per-function code: `cpptoc/SafeWrapper.java`. Code shared by every wrapper (status codes, error details,
   `caught()`, type names): `src/main/resources/io/nativeffm/cpptoc/safe_runtime.cpp`, copied below its marker
   line. It is compiled with GCC or Clang on Linux only: no `#if` for other compilers.
2. `exceptions.sh`: it builds a provider that throws every kind of exception and compares the reports with
   `src/test/cases/exceptions/expected.txt`. A new kind: a case in `store.cpp`, `check.c` and `expected.txt`.
3. `golden.sh --update`: every `expected/*/c/src/*_safe.cpp` changes.
4. If Java must react to it (a new status code): `template/runtime/SafeError.java`, `template/internal/SafeCalls.java`.

## Change how the native libraries are found, bundled or loaded

1. Build side: which libraries and in what order: `elf/LoadOrder.java` (with `elf/ElfFile.java`); the jar
   layout: `GenerateMojo.bundle()`; where the provider library is found: `settings()`, `findLibrary()`.
   Run side: `template/internal/NativeLibraryLoader.java` (and `SafeCalls.ready()`, which calls it).
   `GenerateMojo.platform()` and `NativeLibraryLoader.platform()` must return the same name.
2. Keep the rules: nothing for the user to call or set; `System.load` with a full path only, each library after
   the ones it needs; the variable folder, then the jar, then the generation paths; lazy (no static initializer
   loads), once, and a failure is the same clear `UnsatisfiedLinkError` on every call. jextract's bindings look
   up in the safe wrapper library alone (`SYMBOLS`); a second version of a library already loaded is refused
   (`checkNotLoadedElsewhere`); this JVM's own extraction folders are never touched by the cleanup (their POSIX
   locks would be released).
3. Test: `samples.sh` (the dependencies sample runs from its jar with the provider's folder gone; check its
   expectations still hold), and a bindings project (banana-native-bindings: `BindingsJarTest`), from the jar,
   with `<LIB>_LIBRARY_DIR` set, and with `bundleNativeLibraries` false. `runtime.sh` for several jars and class
   loaders in one JVM (two vendors, two versions, one jar twice). `-Dnative-to-ffm.verbose=true` and
   `-Xlog:library=info` show every load. `LoadOrder`'s command line shows what a library needs.
4. README "Native libraries in the jar".

## Add a golden case

1. `src/test/cases/<case>/include/` with the headers (small: one thing per case).
2. A `case_` line in `golden.sh`: case name, safe wrapper base name, `--array-params` value, then CppToC options
   (`--include-dir`, `--headers`...). `MODULE=...` / `FILES=...` before it for RecordGen's `--module` / `--files`;
   `PROBE_FLAGS=...` for options only the layout probe's compiler gets.
3. `golden.sh --update`, review `expected/<case>/` completely (it is new), and a row in DESIGN.md's case table.

## Requests that are out of scope

* **Another operating system** (Windows, macOS): the plugin is Linux-only by decision. Do not add branches,
  scripts or docs for it; tell the person asking.
* **A dependency** (a JSON library, a template engine): the plugin must stay one jar with nothing to resolve.
* **Loading by library name** (`System.loadLibrary`, `java.library.path`, jextract `--library`): replaced on purpose
  by full-path loading; a different location is what `<LIB>_LIBRARY_DIR` is for.
