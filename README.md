# native-to-ffm-bindings-generator

A Maven plugin that gives Java a clean API for a **provider's C++ library** on Linux, from the provider's headers
and its shared library, as they are shipped. Between Java and the provider it generates a **safe wrapper**: a C function
for every provider function, which no C++ exception gets past.

```
provider headers ─┐   native-to-ffm:generate (generate-sources)
provider library ─┴──►  safe wrapper (C++: generated, compiled, linked to the provider library)
                        jextract bindings of the safe wrapper (low-level FFM)
                        Java API: a value class per struct, an enum per enum, an API class per header
```

No C or JNI code is written by hand. The application calls `RegistryApi.updateRegistry(camera, ...)` with plain
Java objects, and gets a Java exception (or the error handler's decision) when the C++ code throws. The jar the
project builds carries the native libraries too: the application needs it and nothing else.

* [Requirements](#requirements)
* [Quick start](#quick-start)
* [Parameters](#parameters)
* [Why a safe wrapper](#why-a-safe-wrapper)
* [Choosing the provider headers](#choosing-the-provider-headers)
* [The generated packages](#the-generated-packages)
* [What Java gets](#what-java-gets)
* [What the safe wrapper does](#what-the-safe-wrapper-does)
* [Handling C++ exceptions](#handling-c-exceptions)
* [Native libraries: found, bundled and loaded by themselves](#native-libraries-found-bundled-and-loaded-by-themselves)
* [Additional files](#additional-files)
* [Hiding the jextract bindings](#hiding-the-jextract-bindings)
* [Layout check](#layout-check)
* [Deploying](#deploying)
* [Troubleshooting](#troubleshooting)
* [Performance](#performance)
* [Compiler](#compiler)
* [Air-gapped environments](#air-gapped-environments)
* [Building and testing the plugin](#building-and-testing-the-plugin)

The examples use the provider in `src/test/cases/device-registry`: one function,

```cpp
#include "device_registry_types.hpp"      // struct Point, Camera, Lidar, Radar; enum Health; #define REGISTRY_CAPACITY 500

void updateRegistry(int reqType, Camera& camera, Lidar& lidar, Radar& radar,
                    double timeTag, double pendingEvents, void* ptr, void** outPtr,
                    Camera* cameras, Lidar* lidars, Radar* radars,
                    int* sizeOfInternalBuffer, double* cameraCount, double* lidarsCount);
```

## Requirements

Linux (x86-64 or aarch64), and:

* **JDK 25**, also for Maven: the plugin runs in Maven's JVM.
* **Maven 3.9** or later.
* **jextract** for that JDK, from https://jdk.java.net/jextract (it is not on Maven Central): its `bin` folder on
  the `PATH`, or `-Djextract.executable=/opt/jextract-25/bin/jextract`.
* **A C++17 compiler of the family the provider library was built with**: `c++`, `g++` or `clang++`. See
  [Compiler](#compiler).

## Quick start

Install the plugin once (`mvn install` here, or `mvn deploy` to your company's repository; offline: see
[Air-gapped environments](#air-gapped-environments)). In the project that should get the Java API, point it at the
provider's folder, as the provider ships it:

```
sdk/
├── include/                       the provider's headers (subfolders too)
└── lib/libdevreg.so               its library (or in lib/linux-x86_64/), with the libraries it needs
    lib/libdevcore.so.1            (found by themselves: nothing to list)
```

```xml
<plugin>
    <groupId>io.nativeffm</groupId>
    <artifactId>native-to-ffm-bindings-generator</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <executions>
        <execution>
            <goals>
                <goal>generate</goal>       <!-- in generate-sources -->
            </goals>
        </execution>
    </executions>
    <configuration>
        <providerDir>${project.basedir}/sdk</providerDir>
        <!-- only if some pointer parameters point to arrays (a C++ declaration cannot say so) -->
        <providerArrayParameters>
            <providerArrayParameter>cameras=REGISTRY_CAPACITY</providerArrayParameter>
            <providerArrayParameter>lidars=REGISTRY_CAPACITY</providerArrayParameter>
            <providerArrayParameter>radars=REGISTRY_CAPACITY</providerArrayParameter>
        </providerArrayParameters>
    </configuration>
</plugin>
```

That is all a project has to set. Everything else has a default: every header in `include/` is bridged, the
library is the `lib*.so` in `lib/` that the others there do not need (and those it needs are bundled with it), the package is the project's groupId plus the library's name
(`com.example.devreg`), and so on: [Parameters](#parameters) lists them all. The build log starts with what the
defaults became:

```
[INFO] provider headers: [/work/devices/sdk/include], every header
[INFO] provider library: /work/devices/sdk/lib/libdevreg.so (the lib*.so in lib/ that no other library there needs)
[INFO] native libraries, in load order: libdevcore.so.1, libdevreg.so, libdevreg_safe.so; from the system: libstdc++.so.6, libm.so.6, libgcc_s.so.1, libc.so.6
[INFO] Java API: com.example.devreg.api, .types, .runtime (basePackage default), module com.example.devreg; the libraries in the jar, loaded on the first call, DEVREG_LIBRARY_DIR to load them from another folder
[INFO] safe wrapper: /work/devices/target/safe-wrapper (devreg_safe.h, devreg_safe.cpp), /work/devices/target/safe-wrapper/lib/libdevreg_safe.so
[INFO] runs where the system has at least: GLIBC_2.14, GLIBCXX_3.4.21, CXXABI_1.3.9, GCC_3.0 (libc.so.6 GLIBC_2.14; ...)
```

On the next build, if nothing changed: `[INFO] up to date: ...`, and nothing is generated again.

`mvn package` then builds a jar that is all an application needs: the Java API and the native libraries (the
provider's, the ones it needs, and the safe wrapper's), which the API loads by itself on its first call. The
application depends on it like on any jar, and runs with native access enabled. No `java.library.path`, no
`LD_LIBRARY_PATH`:

```sh
java --enable-native-access=com.example.devreg -p app.jar:devices.jar -m app/app.Main
java --enable-native-access=ALL-UNNAMED -cp app.jar:devices.jar app.Main
```

**The examples in this README** choose a few names, which is what most projects do: the Java class of the API
header, the package, and a configuration file to bundle:

```xml
<configuration>
    <providerDir>${project.basedir}/sdk</providerDir>
    <providerHeaders>
        <providerHeader>device_registry_types.hpp</providerHeader>
        <providerHeader>device_registry.hpp=RegistryApi</providerHeader>   <!-- default: DeviceRegistryApi -->
    </providerHeaders>
    <providerArrayParameters>...</providerArrayParameters>
    <basePackage>com.example.devices</basePackage>                       <!-- default: com.example.devreg -->
    <additionalFiles>
        <additionalFile>config/registry.cfg</additionalFile>
    </additionalFiles>
</configuration>
```

What the build writes, all under `target/`:

| folder | what |
|---|---|
| `generated-sources/ffm-api/` | the Java API: `com.example.devices.api`, `.types`, `.runtime`, `.internal`, and `module-info.java` |
| `generated-sources/jextract/` | jextract's bindings of the safe wrapper (`com.example.devices.ffi`) |
| `generated-resources/native-to-ffm/` | `com/example/devices/native/linux-x86_64/`: `libdevcore.so.1` (a library `libdevreg.so` needs), `libdevreg.so`, `libdevreg_safe.so`, `libraries.txt`; `com/example/devices/native/files/registry.cfg` |
| `safe-wrapper/` | the intermediate step, to read when investigating: C views of the headers (`include/`), the safe wrapper (`include/devreg_safe.h`, `src/devreg_safe.cpp`), its library (`lib/libdevreg_safe.so`), the model (`devreg_model.json`) |

Three runnable examples, each a project of its own: `src/test/samples/matlab` (MATLAB Coder style code),
`src/test/samples/multi-header` (eight headers, every one bridged) and `src/test/samples/dependencies` (a provider
library that needs two more of the provider's libraries, with an application of it).

## Parameters

Each parameter is a `<configuration>` element. A list is written element by element, or comma-separated:
`<providerHeaders>device_registry_types.hpp,device_registry.hpp=RegistryApi</providerHeaders>`. The same
descriptions, from the plugin itself: `mvn help:describe -Dplugin=io.nativeffm:native-to-ffm-bindings-generator
-Ddetail` (needs maven-help-plugin).

**What a project sets**

| parameter | default | |
|---|---|---|
| `providerDir` | none: set it (or `providerIncludeDirs` and `providerLibraryDir`) | the provider's root folder: headers in `include/`, the library in `lib/`. `-Dnative-to-ffm.providerDir=/opt/sdk` |
| `providerHeaders` | every header in the include folders | the headers to bridge to Java, `header[=JavaClass]`; see [below](#choosing-the-provider-headers) |
| `providerArrayParameters` | none | pointer parameters that point to arrays, `[function.]param=size` (a number or a `#define`) |

**Optional: the provider**

| parameter | default | |
|---|---|---|
| `providerIncludeDirs` | `providerDir/include`, else `providerDir` | the include folders: the headers, and where the headers they include are looked up |
| `providerHeaderExcludes` | none | with no `providerHeaders`: the headers to leave out, as globs (`internal/**`) |
| `providerLibraryDir` | the first that exists: `providerDir/lib/linux-<arch>`, `providerDir/lib`, `providerDir` | the folder with the provider library |
| `providerLibrary` | the `lib*.so` in `providerLibraryDir` that no other library there needs | its name, without `lib` and `.so`: `devreg` for `libdevreg.so`. With several such libraries, the build stops and names them. The libraries it needs from that folder are found, bundled and loaded first by themselves; see [Native libraries](#native-libraries-found-bundled-and-loaded-by-themselves) |
| `providerLibrarySearchDirs` | none | more folders where the libraries the provider library needs are, if the provider ships them elsewhere than next to it (`lib/thirdparty/`) |
| `providerRuntimeLibraries` | none | only for libraries the provider library loads itself (`dlopen`), which no DT_NEEDED entry names: bundled, with what they need, and loaded before it |
| `providerExceptions` | none | the provider's own exception types, `Type[=member]`; see [Handling C++ exceptions](#4-map-the-providers-own-exception-types) |
| `providerExceptionHeaders` | none | headers that declare them, if the bridged headers do not include them |
| `providerDefines` | none | macros the provider's headers are read with, `NAME` or `NAME=value` (`<providerDefine>SDK_V2</providerDefine>`): given to jextract and to the C++ compiler alike, so the C views and the safe wrapper see the same structs |

**Optional: the Java API and the jar**

| parameter | default | |
|---|---|---|
| `basePackage` | groupId + library name: `com.example.devreg` | the Java API's base package: `.api`, `.types`, `.runtime`, `.internal`, `.ffi` under it; see [The generated packages](#the-generated-packages) |
| `moduleName` | `basePackage` | the module in the generated `module-info.java`, which exports `.api`, `.types` and `.runtime`; see [Hiding the jextract bindings](#hiding-the-jextract-bindings) |
| `generateModuleInfo` | `true` | `false`: no `module-info.java` (to write your own, or to have none) |
| `additionalFiles` | none | files or folders to put into the jar with the libraries (configuration files, licences, data); an entry may be a comma-separated list; see [Additional files](#additional-files) |
| `autoLoadNativeLibraries` | `true` | the API loads the libraries by itself, on its first call; `false`: the application calls `NativeLibraries.load()` first. An application can override it with `-D<basePackage>.autoLoadNativeLibraries=true\|false`. See [Native libraries](#native-libraries-found-bundled-and-loaded-by-themselves). `-Dnative-to-ffm.autoLoadNativeLibraries` |
| `bundleNativeLibraries` | `true` | puts the libraries into the jar (the provider library, the ones it needs, the safe wrapper's); `false`: the API loads them from where they are now. See [Native libraries](#native-libraries-found-bundled-and-loaded-by-themselves) |
| `libraryDirVariable` | `<PROVIDERLIBRARY>_LIBRARY_DIR`: `DEVREG_LIBRARY_DIR` | the environment variable (or system property) that names another folder to load the libraries from, at run time |
| `apiOutputDirectory` | `target/generated-sources/ffm-api` | the Java API: a source folder of the project |
| `jextractOutputDirectory` | `target/generated-sources/jextract` | jextract's output: a source folder of the project |

**Optional: the safe wrapper** (an intermediate step; see [Why a safe wrapper](#why-a-safe-wrapper))

| parameter | default | |
|---|---|---|
| `safeWrapperName` | the library's name: `devreg` | base name of its files, `devreg_safe.h`, `devreg_safe.cpp`, `devreg_model.json`, and of jextract's class `devreg_safe_h` |
| `safeWrapperPrefix` | `safe_` | prefix of the wrapper functions: `safe_updateRegistry` |
| `safeWrapperLibrary` | `<providerLibrary>_safe`: `devreg_safe` | the safe wrapper library's name |
| `safeWrapperDirectory` | `target/safe-wrapper` | its header, source and model, and the C views. Set it to a folder of the project to keep them in version control: a change in the provider's headers then shows up as a diff |
| `safeWrapperLibraryDir` | `<safeWrapperDirectory>/lib` | the safe wrapper library |
| `safeWrapperCompiler` | `$CXX`, else `c++` | the C++ compiler; `-Dnative-to-ffm.compiler=clang++` |
| `safeWrapperCompilerOptions` | none | more options for the C++ compiler, after the defaults (`-std=c++20` wins over the default `-std=c++17`). Only the compiler gets them: a define that changes the headers' structs belongs in `providerDefines`, and the [layout check](#layout-check) stops the build if it is here |

**Optional: tools**

| parameter | default | |
|---|---|---|
| `jextractExecutable` | `jextract` (on the PATH) | `-Djextract.executable=/opt/jextract-25/bin/jextract` |
| `force` | `false` | regenerate even when nothing changed. `-Dnative-to-ffm.force=true` |
| `skip` | `false` | `-Dnative-to-ffm.skip` |

**Up to date, nothing generated.** The goal fingerprints what the output depends on: the headers' and libraries'
contents, the additional files, the configuration, the plugin, the JDK, jextract and the C++ compiler (the one
`c++` really runs). It also fingerprints its
output folders, as it left them. When none of this changed since the last generation, it skips the generation, logs
`up to date: ...`, and leaves the generated files untouched (no recompilation, no IDE reindexing). An unchanged
build then costs what Maven itself costs. A changed header, a new provider library, a deleted or edited generated
file, `mvn clean` or `-Dnative-to-ffm.force=true` regenerates. Then the Java packages are deleted and rewritten,
and the safe wrapper library is rebuilt only when its source or its compile command changed.

## Why a safe wrapper

```
provider headers                                       the provider's C++ headers, untouched
   │
   │ 1. CppToC (providerHeaders, and the headers they need)
   ├──► safe-wrapper/include/device_registry_types.h   C view of the types: structs, enum, #defines
   ├──► safe-wrapper/include/device_registry.h         C view of the API header (updateRegistry is C++: not in it)
   ├──► safe-wrapper/include/devreg_safe.h             the safe wrapper's API: int safe_updateRegistry(...)
   ├──► safe-wrapper/src/devreg_safe.cpp               the safe wrapper: calls updateRegistry inside try/catch
   └──► safe-wrapper/devreg_model.json                 the model: what each header defines, for RecordGen
            │
            │ 2. BuildSafeLib (c++ -shared ... -ldevreg; skipped when up to date)
            ▼
        safe-wrapper/lib/libdevreg_safe.so   ──links to──►   the provider library, libdevreg.so
   │
   │ 3. the two libraries                     ->  the jar's resources: com/example/devices/native/linux-x86_64/
   │ 4. jextract  devreg_safe.h               ->  com.example.devices.ffi (low-level FFM bindings)
   │ 5. RecordGen model + jextract output     ->  com.example.devices.api (RegistryApi, DeviceRegistryTypes),
   │                                              .types (Camera, Lidar, ...), .runtime (NativeArray, SafeWrapper, ...)
   ▼
RegistryApi.updateRegistry(...)  ──►  safe_updateRegistry (C linkage)  ──►  updateRegistry (C++ linkage, provider)
```

* **FFM calls functions with C linkage only.** A function outside an `extern "C"` block is exported only under its
  mangled C++ name (`_Z14updateRegistryiR6CameraR5Lidar...`, which differs between compilers), so there is no
  symbol for Java to find. The safe wrapper is C++: it calls the provider function by name, and exports
  `safe_updateRegistry` with C linkage.
* **jextract reads C only.** CppToC writes a C view of each header with the same layout: references become
  pointers (a reference *is* passed as a pointer); namespaces, methods, access specifiers and default member
  initializers are dropped (none of them change the layout); `enum class` becomes a C enum; `constexpr` constants
  become `#define`s.
* **A C++ exception must never reach the JVM.** If one unwinds into Java frames, the process ends (exit code 134,
  `terminate called after throwing an instance of 'std::out_of_range'`). The safe wrapper catches everything.

## Choosing the provider headers

CppToC gets the include folders (`providerIncludeDirs`) and the headers to bridge to Java (`providerHeaders`).
Paths are relative to an include folder (`pricing/pricing.hpp`); globs work (`sensor*.h`).

**Minimal conversion to C.** Only the bridged headers are converted, plus the headers they include that define
something they use: a type, typedef, constant, enum or macro. For MATLAB's `sensor.h`, that is `rtwtypes.h` (for
`real_T`, `boolean_T`, `creal_T`...). `coder_array.h` is included too, but only a function that cannot be bridged
uses it (`coder::array` is a C++ template), so it is not converted and its `#include` is left out of the C view.
C library includes (`<cstddef>`, `<cstdlib>`) are kept only if the header uses something from them (`size_t`):
otherwise jextract would bring half of libc into the bindings. Nothing else in the folder is read. The build shows
what it did with each header:

```
CppToC: 4 headers bridged to Java, 1 more converted to C (used by them), 1 included but not needed
  bridged   sensor.h             -> SensorApi: 7 functions (7 with C++ linkage), 1 not translated
  bridged   sensor_initialize.h  -> SensorApi: 1 function (1 with C++ linkage)
  bridged   sensor_terminate.h   -> SensorApi: 1 function (1 with C++ linkage)
  bridged   sensor_types.h       -> SensorTypes: 2 structs, 1 enum
  converted rtwtypes.h           for boolean_T, char_T, creal_T, int32_T, real_T (used by sensor.h, sensor_types.h): ...
  skipped   coder_array.h        not needed: the bridged headers use nothing it defines
  (2 other headers in [include] not used)
```

**Java classes.** For each bridged header:

* **its types are split into classes**: every struct is an immutable class of its own (`Camera.java`,
  `Struct0T.java`), every enum a Java enum (`Health.java`). Types it uses from headers that are converted but not
  bridged (MATLAB's `creal_T`) get classes too;
* **its functions and constants stay together in one class**: `device_registry.hpp=RegistryApi` names it; by
  default it is the header's name, with "Api" for headers with functions (`sensor.h` -> `SensorApi`,
  `sensor_types.h` -> `SensorTypes`). Several headers can name the same class: MATLAB's `sensor_initialize.h` and
  `sensor_terminate.h` go into `SensorApi` with `sensor.h`. A header with types only and no constants gets no class
  of its own.

**Headers in the folder:**

* Includes between headers: `#include "x.h"` (next to the header, or in an include folder) and `#include <x.h>`
  when `x.h` is one of the provider's become includes of the C views.
* One translation unit: the safe wrapper includes the bridged headers no other bridged header includes. A header
  without include guard is fine as long as only one header includes it, or it holds only `#define`s and
  declarations; otherwise CppToC warns, because the C++ compiler would see its structs twice.
* A header that is not self-contained (it uses a type without including the header that defines it, relying on
  "include x.hpp first") is included after a header that brings those types; CppToC says so in a warning.
* Names across headers: a struct defined in two headers (in different C++ namespaces) is reported; two functions
  with the same name get `safe_f` and `safe_f_2`.
* With no `providerHeaders`, every header in the folders is bridged, except the `providerHeaderExcludes`.

### MATLAB Coder output

MATLAB Coder's C++ code works as it is (`src/test/samples/matlab` is in its style).

| MATLAB generates | C view (for jextract) | Java |
|---|---|---|
| `typedef double real_T;` ... in `rtwtypes.h` | the same typedefs, converted only because they are used | `double`, `int`, `boolean`, ... |
| `struct struct0_T { real_T weight; char_T name[16]; };` | `typedef struct struct0_T {...} struct0_T;` | `Struct0T` (`name` is a `String`) |
| `enum class SensorKind : int { Temperature = 0, ... };` | `typedef enum SensorKind {...} SensorKind;` | `enum SensorKind` |
| `namespace sensorlib { extern void sensor(const struct0_T *in, double out[3]); }` | (C++ linkage: through `safe_sensor`) | `SensorApi.sensor(Struct0T in, double[] out)`: `out` is copied back |
| `const double weights[1000]` | the same | `double[] weights`, at least 1000 elements (checked in Java) |
| `void sensor_initialize();` in `sensor_initialize.h` | `int safe_sensor_initialize(void);` | `SensorApi.sensorInitialize()` with `sensor_initialize.h=SensorApi` |
| `coder::array<double, 2U>&` (variable-size arrays) | not translated, with a warning | — |
| `throw std::runtime_error(...)` (run-time checks) | caught in the safe wrapper | `SafeException` / your handler |

`coder::array` is a C++ template, which has no C equivalent: generate the entry points that cross into Java with
fixed-size (or bounded) arguments.

## The generated packages

The generated classes go into five packages under `basePackage`, one per role:

| package | what | for |
|---|---|---|
| `com.example.devices.api` | a class per bridged header, with its functions and constants: `RegistryApi`, `DeviceRegistryTypes` (constants only) | the application |
| `com.example.devices.types` | a value class per struct, an enum per enum: `Camera`, `Lidar`, `Radar`, `Point`, `Health` | the application |
| `com.example.devices.runtime` | what the API is used with: `NativeArray`, `Ref`, `NativeRecord`, `NativeEnum`; error handling: `SafeWrapper`, `SafeError`, `SafeException`, `SafeErrorHandler`; `AdditionalFiles`; `NativeLibraries` (loading, if the application takes it over) | the application |
| `com.example.devices.internal` | what the generated classes share: `RecordSupport`, `SafeCalls`, `NativeLibraryLoader` | the generated code only |
| `com.example.devices.ffi` | jextract's bindings of the safe wrapper | the generated code only |

```java
import com.example.devices.api.RegistryApi;
import com.example.devices.types.Camera;
import com.example.devices.runtime.NativeArray;
import com.example.devices.runtime.SafeWrapper;
```

The generated module exports the first three, and the last two cannot be used from outside it (see
[Hiding the jextract bindings](#hiding-the-jextract-bindings)). Without a module (`generateModuleInfo` false, or the
jar on the class path) they are visible, but `internal` and `ffi` are not part of the API: their classes can
change with every generation.

A struct or enum named like a class of `runtime` or `internal`, or like a JDK class the generated code uses
(`Ref`, `String`, `Arena`, ...), gets a `Struct` or `Enum` suffix (`RefStruct`), with a warning.

## What Java gets

| C++ (provider header) | safe wrapper (C) | Java (`RegistryApi`) |
|---|---|---|
| `void updateRegistry(...)` (C++ linkage) | `int safe_updateRegistry(...)` (C linkage) | `void updateRegistry(...)`, plus an overload with `Ref`s for the three structs |
| `Camera& camera` | `Camera *camera` (not NULL) | `Camera camera` (not null), or `Ref<Camera>`: gets back what C++ wrote |
| `const Radar& r` | `const Radar *r` (not NULL) | `Radar r` (not null) |
| `Point point` (by value) | `const Point *point` (not NULL) | `Point point` (not null) |
| `Camera* cameras` (in `providerArrayParameters`) | `Camera *cameras` (not NULL) | `NativeArray<Camera>`: passed as is, not copied; size checked |
| `Camera* camera` (not configured) | `Camera *camera` | `Camera` / `Ref<Camera>`, `null` passes NULL |
| `int*`, `double*`, ... | the same | `Ref<Integer>`, `Ref<Double>`, ...: in/out; `Ref.none()` passes NULL (an optional output) |
| `int& count` | `int *count` (not NULL) | `Ref<Integer>` (not null) |
| `void** outPtr` / `void* ptr` | the same | `Ref<MemorySegment>` / `MemorySegment` |
| `Point* origin` (a struct field) | the same | `Pointer<Point>`: the address, read when asked; see [Value classes](#value-classes) |
| `void (*cb)(int)`, `Callback cb` (a function pointer) | the same | a Java interface (a lambda), or `NativeCallback<...>`: see [Callbacks](#callbacks) |
| `Engine* e` / `Engine& e` / `Engine** out` (an opaque type) | `Engine *e` / `Engine *e` (not NULL) / `Engine **out` | `Engine e` (a [handle](#handles); `null` passes NULL) / `Engine e` (not null) / `Ref<Engine>` |
| `R f(...)` (returns a value) | `int safe_f(..., R *result)` | `R f(...)` |
| `enum Health { GREEN, ... }` / `enum class E { ... }` | `typedef enum Health { GREEN, ... } Health;` | `enum Health` |
| `enum class Small : uint8_t` | `typedef uint8_t Small;` + constants | `byte` |
| `#define REGISTRY_CAPACITY 500` / `constexpr int MAX = 8;` | `#define` | `DeviceRegistryTypes.REGISTRY_CAPACITY` (the class of the header that defines it) |
| `extern "C"` functions | declared in the C view too | the same as C++ ones (through the safe wrapper) |
| functions in a `namespace` | `safe_<name>` | `<name>(...)` |
| struct with methods, constructors, defaults | the data members | the value class (fields start at zero) |
| class with virtual functions, private data or a base class | opaque: `typedef struct X X;` | a handle class `X` (pointers only) |
| struct with bit-fields (`unsigned ready : 1;`) | opaque: Java could not read or write them | a handle class (pointers only) |
| `struct __attribute__((packed))`, `alignas(16)`, `[[gnu::packed]]`, `#pragma pack` | kept: `__attribute__((packed))`, `aligned(16)`, the pragma | the same layout, [checked](#layout-check) |
| templates, operators, `std::string`, `T&&` | skipped, with a warning | — |

CppToC prints a warning for everything it skips or changes, with the header line.

### Value classes

Every struct becomes an immutable `final class` with:

* `EMPTY` and a default constructor (`new Lidar()`, equal to `Lidar.EMPTY`), `isEmpty()`, a getter per field
  (`lidar.getWeight()`; booleans too: `getCalibrated()`), `builder()` / `toBuilder()`
  (`Lidar.builder().weight(2.5).build()`; list and string sizes are checked against the C array sizes in
  `build()`), and `equals` / `hashCode` / `toString` with record semantics (fields kept as `MemorySegment` compare
  by address);
* `from(segment)`, `fromPointer(pointer)`, `pointer(address)`, `toPointer(allocator)`, `toNative(allocator)`,
  `writeTo(segment, offset, allocator)`, and
  `LAYOUT`, the struct's C layout (checked against the C++ compiler's);
* `allocateArray(arena, n)` for a `NativeArray<Lidar>`, and for every primitive or enum field `xAt(array, i)` and
  `setXAt(array, i, value)`: zero-copy access to one field of one element.

`EMPTY` is what an all-zero struct reads as: 0, `""`, lists of zeros, nested structs of zeros, `null` pointers.

**Pointer fields are `Pointer<T>`.** A field `Point *origin` is a `Pointer<Point>` (`null` for `NULL`): the
address, read only when asked (`lidar.getOrigin().get()` copies the `Point` now; `set(point)` writes through it).

* Reading a struct never follows its pointers, so a pointer the provider left dangling or uninitialized cannot
  crash the JVM unless it is used. A struct that points to itself or to its own type (`Node *next`) needs nothing
  special.
* Writing the struct back gives C++ the address it had: a pointer into the provider's own memory stays one, and
  passing a struct through Java changes nothing.
* A pointer Java makes points to memory the caller chooses: `point.toPointer(arena)` copies the `Point` into
  `arena`, which must outlive every use C++ makes of it (`Lidar.builder().origin(point.toPointer(arena))`).
  Writing a struct allocates nothing.
* Two pointers, and so two structs, are equal when their addresses are, as in C.

**Enum fields keep their C value.** `getMode()` is the Java constant, or `null` for a value the Java enum has no
constant for (a newer provider's, say); `getModeValue()` is always the value the struct holds, and writing the
struct back to C (or `toBuilder()`) keeps it, so passing a struct through Java does not change it. The builder
takes either: `mode(Mode.ON)` or `modeValue(7)`. A function that returns an unknown value throws
`IllegalArgumentException` (`no Mode constant has the value 7`): regenerate the bindings from the newer headers.

### Handles

A type Java cannot see into (a class with virtual functions, private data or a base class, a struct with
bit-fields) is opaque in C, and Java gets a **handle** class for it in `.types`: a typed address.

```java
Engine engine = NastyApi.createEngine(1);       // Engine *createEngine(int kind): null for NULL
NastyApi.runEngine(engine);                     // void runEngine(Engine& engine): not null
NastyApi.destroyEngine(engine);                 // the provider frees it, as in C++
```

* An `Engine` cannot be passed where a `Bits` is expected, as a `MemorySegment` could. Handles of the same
  object are equal (`equals`, `hashCode` by address); `toString()` shows the address.
* A handle does not own the object: nothing frees it when it is no longer used. Call the provider's function that
  frees it, as C++ code would, and do not use the handle after that.
* `Engine.of(segment)` makes one from an address that came from elsewhere (a jextract call); `engine.address()` is
  the address. A struct field of type `Engine *` is an `Engine` too, and `Engine **out` is a `Ref<Engine>`.
* A struct whose layout jextract's output does not give (a jextract bug on that header) is a handle too, with a
  warning, rather than a `MemorySegment`.

### Callbacks

A function pointer parameter takes a Java lambda. Its interface has the callback's Java types: a struct is a
value (a copy), an enum a Java enum, a `const char *` a `String`, an opaque type a handle, other pointers a
`MemorySegment`. A typedef (`typedef int (*Visitor)(const Header&, Mode, const char*, void*)`) becomes an
interface in `.types`, shared by every function that takes it; a function pointer declared in place
(`void countOnThread(int n, void (*cb)(int i))`) a nested one, `WireApi.CountOnThreadCb`.

```java
int sum = WireApi.visitAll(3, (header, mode, label, user) -> header.getLength() * 10, MemorySegment.NULL);
WireApi.countOnThread(100, i -> counted.addAndGet(i));      // called from the provider's own thread: fine
```

* **A lambda lives for the call.** Its upcall stub is made for the call and freed when the call returns, so it
  suits functions that call back before they return (visitors, sorting, iteration), from any thread.
* **An exception never reaches C++.** One that left a callback would end the JVM, so the stubs catch everything.
  The first exception is rethrown by the API method when the call returns; until then the callback is not called
  again, and C++ gets 0 (or `NULL`) from it.
* **A callback the provider keeps** (a listener, a registration) must outlive the call: allocate it in an arena
  and pass it to the overload that takes a `NativeCallback`. It is valid until the arena is closed: unregister it
  first. Its exceptions cannot reach a caller (the provider may call it at any time, from any thread): they go
  to the calling thread's uncaught exception handler.

```java
try (Arena listeners = Arena.ofShared()) {
    NativeCallback<WireApi.RegisterListenerListener> listener =
            WireApi.RegisterListenerListener.allocate(event -> events.add(event), listeners);
    WireApi.registerListener(listener);
    ...
    WireApi.unregisterListener();
}
```

A function pointer that is a struct field stays a `MemorySegment`, as does one whose signature has no C form.

### Optional outputs and errno

A pointer output (`int *count`, `void **out`, `Camera *camera` in the `Ref` overload, `Engine **out`) may be
`Ref.none()`: the function gets `NULL`. Pass it only where the provider documents the output as optional (it
skips it); a function that writes through the pointer without checking would crash. A `null` `Ref` is taken for
a mistake and throws `NullPointerException` before the call, as before; a C++ reference (`int&`) is never NULL,
so `Ref.none()` there throws `IllegalArgumentException`.

```java
SensorApi.stats(count, Ref.none());             // void stats(int *count, double *mean): mean skipped
```

For providers that report errors through `errno`, `SafeWrapper.lastErrno()` is `errno` as the last provider
function called on this thread left it. The safe wrapper calls each function with `errno` 0 and keeps the value
right after it returns, before the JVM or the next call can change it; 0 means the function did not set it.

```java
if (FileApi.openLog(path) < 0) {
    int errno = SafeWrapper.lastErrno();        // ENOENT (2), say
}
```

### Arrays: `NativeArray`

```java
try (Arena arena = Arena.ofConfined()) {                // Java owns the memory
    NativeArray<Camera> cameras = Camera.allocateArray(arena, DeviceRegistryTypes.REGISTRY_CAPACITY);
    ...
    RegistryApi.updateRegistry(DeviceRegistryTypes.REQ_ADD, camera, Lidar.EMPTY, Radar.EMPTY, timeTag, pending,
            MemorySegment.NULL, buffer, cameras, lidars, radars, bufferSize, cameraCount, lidarCount);
    Camera first = cameras.get(0);                      // an immutable copy of one element
}                                                       // closing the arena frees the arrays
```

* `get`, `set`, `clear(i)`, `clear()`, `size()`, `elementSize()`, `byteSize()`, `segment()`.
* **The memory is shared with C++**, not copied: what it writes is visible at once, and what Java writes is
  visible to it on its next call. Change an array from Java only if the provider keeps nothing about it between
  calls.
* **The array size is a contract the signature does not carry.** A C++ `Camera*` takes no length, so list such
  parameters in `providerArrayParameters` with the size the provider assumes. The generated code checks every
  `NativeArray` against it and throws `IllegalArgumentException` before the call for a smaller one.
* A struct C++ stores in an array keeps its pointer fields: what they point to must stay valid as long as C++
  uses them. `cameras.allocator()` allocates memory that lives as long as the array, for `point.toPointer(...)`.

Other struct and string arguments are copied into per-thread scratch memory that is reused when the call returns.
For a function that keeps such a pointer after returning, call the jextract method (`safe_<name>` in
`<basePackage>.ffi.<name>_safe_h`) with your own `Arena`. In the generated module that package is hidden: such code goes
into the bindings module, or gets an explicit `--add-exports` (see below).

## What the safe wrapper does

For every provider function `F`, CppToC writes a wrapper. For `updateRegistry`:

```cpp
// void updateRegistry(int reqType, Camera& camera, Lidar& lidar, Radar& radar, ...)
SAFE_API int safe_updateRegistry(int reqType, Camera *camera, Lidar *lidar, Radar *radar,
                                 double timeTag, double pendingEvents, void *ptr, void **outPtr,
                                 Camera *cameras, Lidar *lidars, Radar *radars,
                                 int *sizeOfInternalBuffer, double *cameraCount, double *lidarsCount) noexcept {
    if (camera == nullptr) return safe_detail::null_argument("updateRegistry", "camera", "a C++ reference");
    ...                                                      // lidar, radar; the three arrays
    try {
        ::updateRegistry(reqType, *camera, *lidar, *radar, timeTag, pendingEvents, ptr, outPtr,
                         cameras, lidars, radars, sizeOfInternalBuffer, cameraCount, lidarsCount);
        return SAFE_OK;
    } catch (...) {
        return safe_detail::caught("updateRegistry");        // SAFE_CPP_EXCEPTION or SAFE_UNKNOWN_EXCEPTION
    }
}
```

* Return value: a status (`SAFE_OK`, `SAFE_NULL_ARGUMENT`, `SAFE_CPP_EXCEPTION`, `SAFE_UNKNOWN_EXCEPTION`). A
  function that returns something gets one more parameter, `R *result`, for its return value. After a failure,
  `safe_last_error_type()` (the demangled C++ type: `std::invalid_argument`, or `int` for `throw 42`) and
  `safe_last_error_message()` (`what()`) describe it. They are thread-local.
* NULL checks before the call: references, structs passed by value, and the `providerArrayParameters`.
* `Point point` (by value) is passed as `const Point *`; `const int&` as `int`.
* `safe_layout_Camera(...)` and so on: the C++ compiler's `sizeof`, `alignof` and `offsetof` of every field.

Each declaration in the safe wrapper's header carries a `/** @wraps <original declaration> */` line, for the
reader. The Java method looks like the provider function (`Camera camera`, not `MemorySegment`), because RecordGen
works from the model, which records each parameter as the provider declares it.

## Handling C++ exceptions

Every Java call to the provider goes through the safe wrapper, which catches **every** exception the provider's
C++ code throws (`catch (...)` around each call): none reaches the JVM. Java receives it as a `SafeError`, and an
error handler you choose decides what happens.

### 1. What Java gets

| the provider throws | `code()` | `exceptionType()` | `message()` | `isMapped()` |
|---|---|---|---|---|
| a `std::exception` (any subclass) | `CPP_EXCEPTION` | its own type: `std::out_of_range`, `vendor::Locked` | `what()` | `true` |
| a type listed in `providerExceptions` (step 4) | `CPP_EXCEPTION` | its type: `vendor::Error` | the member you named | `true` |
| a string: `throw "busy"`, a `std::string` | `UNKNOWN_EXCEPTION` | `const char*`, `std::string` | the string | `false` |
| a number: `throw 503` | `UNKNOWN_EXCEPTION` | `int`, `long`, `double`, ... | the number | `false` |
| any other type | `UNKNOWN_EXCEPTION` | its type: `vendor::Opaque` | empty | `false` |
| nothing: a NULL reference or array | `NULL_ARGUMENT` | empty | which argument | `false` |

Also `function()` (the provider function, `updateRegistry`), `isException()` (true for the first five rows), and
`toString()`, a one-line report:

```
updateRegistry: std::out_of_range: unknown reqType 7 (SAFE_CPP_EXCEPTION)
updateRegistry: const char*: registry is busy (SAFE_UNKNOWN_EXCEPTION)
updateRegistry: vendor::Opaque, no message (not a std::exception and not mapped) (SAFE_UNKNOWN_EXCEPTION)
```

A *mapped* exception is one whose type the safe wrapper knows, so it can give you its message. Any other exception
is still caught and reported, with its type, and with its value if it is a string or a number.

### 2. Catch it: the default

By default (`SafeErrorHandler.THROW`) a failed call throws `SafeException`, an unchecked exception that carries
the `SafeError`:

```java
try {
    RegistryApi.updateRegistry(request, camera, Lidar.EMPTY, Radar.EMPTY, ...);
} catch (SafeException e) {
    SafeError error = e.error();
    error.exceptionType();   // "std::out_of_range"
    error.message();         // "unknown reqType 7"
    error.isMapped();        // true
}
```

### 3. Decide per kind: handle what you know, report the rest

Set one handler for the whole application (every API class of the package uses it). The handler runs on the
calling thread, right after the failed call. If it throws, the call ends with that exception
(`RegistryBusyException`, `ProviderException` and `log` stand for your own classes):

```java
SafeWrapper.setErrorHandler(error -> {
    if (error.isMapped()) {
        switch (error.exceptionType()) {                       // the provider's errors you know
            case "vendor::Locked" -> throw new RegistryBusyException(error.message());
            case "std::out_of_range" -> throw new IllegalArgumentException(error.message());
            default -> throw new ProviderException(error.toString());
        }
    }
    log.error("unexpected C++ exception: " + error);           // not mapped: report it...
    throw new SafeException(error);                            // ...and still fail the call
});
```

### 4. Map the provider's own exception types

Many SDKs throw their own classes, not derived from `std::exception` (`vendor::Error` with a `message()`). By
default these arrive as `UNKNOWN_EXCEPTION` with their type but no message. To get the message, list them with
the member that gives it:

```xml
<!-- Type[=member]: a function (message()) or a field (code) returning a string or a number; a derived class first -->
<providerExceptions>
    <providerException>vendor::Timeout=message()</providerException>
    <providerException>vendor::Error=message()</providerException>
    <providerException>vendor::Fault=code</providerException>
</providerExceptions>
<!-- only if the bridged headers do not include the header that declares them -->
<providerExceptionHeaders>
    <providerExceptionHeader>vendor/errors.hpp</providerExceptionHeader>
</providerExceptionHeaders>
```

The safe wrapper then catches these types first, before `std::exception`, and reports them as `CPP_EXCEPTION` with
their message: `isMapped()` is true. Two things to check:

* **A typo in the type name** gives a C++ compiler error in `<name>_safe.cpp` naming the type. CppToC also warns
  if it cannot find the type in the headers it read and no `providerExceptionHeaders` are given.
* **List a derived class before its base.** Otherwise the base catches it first. The type reported is still the
  exception's real (derived) type, but its message comes from the base class's member.

`src/test/exceptions.sh` shows the result for each kind, with and without the mapping (expected output in
`src/test/cases/exceptions/expected.txt`).

### 5. Other policies

```java
SafeWrapper.setErrorHandler(SafeErrorHandler.LOG);      // log a warning (System.Logger) and let the call return
SafeWrapper.setErrorHandler(SafeErrorHandler.IGNORE);   // let the call return, silently
SafeWrapper.setErrorHandler(SafeErrorHandler.THROW);    // back to the default

// for one block of code, on this thread only (a ScopedValue): here, collect the failures and carry on
List<SafeError> problems = new ArrayList<>();
SafeWrapper.runWithErrorHandler(problems::add, () -> {
    for (Camera c : batch) RegistryApi.updateRegistry(REQ_ADD, c, Lidar.EMPTY, Radar.EMPTY, ...);
});
double count = SafeWrapper.callWithErrorHandler(SafeErrorHandler.IGNORE, () -> {
    RegistryApi.updateRegistry(REQ_ADD, camera, Lidar.EMPTY, Radar.EMPTY, ...);   // a failure here is ignored
    return cameraCount.get();
});
```

* A handler that returns makes the call return 0, `false` or `null`. In/out `Ref`s keep their previous values:
  nothing is copied back from a failed call.
* After a failure the provider library keeps working: the next call is a normal call.
* `null` for a C++ reference is rejected in Java (`NullPointerException`) before the call. The safe wrapper's own
  NULL check (`NULL_ARGUMENT`) protects code that calls the `safe_*` functions directly.

### 6. What no safe wrapper can catch

* **A crash in the provider's code** (segmentation fault, `abort()`), or memory corruption. It is not an
  exception, and it ends the process. Run the provider in a separate process if you need to survive it.
* **An exception on a thread the provider starts itself**, one that escapes a `noexcept` function or a
  destructor, or one thrown while another is in flight. C++ calls `std::terminate` for these before any catch.
* **A safe wrapper built with a different compiler family or C++ runtime than the provider library.** Its catch
  may then not recognize the provider's exceptions. See [Compiler](#compiler).

## Native libraries: found, bundled and loaded by themselves

An application of the bindings is plain Java: it calls the API, and the native libraries are there. It does not
name a library, set `java.library.path` or `LD_LIBRARY_PATH`, copy files, or call anything first. Three parts make
that work.

**1. The build finds every library the provider library needs.** A shipped provider library usually needs more
libraries of the same provider (`libdevreg.so` needs `libdevcore.so.1`, which needs `libdevutil.so.2`...), built
without an rpath: on their own they find each other only through `LD_LIBRARY_PATH`. The goal reads the provider
library's ELF dynamic section (its DT_NEEDED entries, and theirs, in plain Java: no `ldd`, no `readelf`) and looks
each one up like the dynamic linker does, in the library's `$ORIGIN` RUNPATH and in the provider's library folder.
What it finds there is the provider's, and goes into the jar; the rest is the system's (`libstdc++.so.6`,
`libc.so.6`...) and stays the system's. The build log shows both:

```
[INFO] native libraries, in load order: libdevutil.so.2, libdevcore.so.1, libdevreg.so, libdevreg_safe.so; from the system: libstdc++.so.6, libm.so.6, libgcc_s.so.1, libc.so.6
```

It warns about what may not work where the application runs: a library needed from the system that this machine
does not have either, a dependency without a SONAME. Nothing has to be listed: `providerRuntimeLibraries` is only
for libraries the provider loads itself, with `dlopen`, which no DT_NEEDED entry names.

To see what a provider library brings before writing any configuration:

```sh
java -cp native-to-ffm-bindings-generator-1.0.0-SNAPSHOT.jar io.nativeffm.elf.LoadOrder sdk/lib/libdevreg.so
```

**2. The jar carries them, in order** (by default; `bundleNativeLibraries` false leaves them where they are), each
under the name the dynamic linker knows it by, its SONAME:

```
com/example/devices/native/linux-x86_64/libraries.txt       the load order: each library after the ones it needs
com/example/devices/native/linux-x86_64/libdevutil.so.2     the provider library's dependencies
com/example/devices/native/linux-x86_64/libdevcore.so.1
com/example/devices/native/linux-x86_64/libdevreg.so        the provider library
com/example/devices/native/linux-x86_64/libdevreg_safe.so   the safe wrapper library, last
com/example/devices/native/files/registry.cfg               the additional files
```

`libraries.txt` also records, as comments, the oldest system the libraries run on (see [Deploying](#deploying)).
If it ever disagrees with the API classes (a jar put together from two builds), loading stops with a clear error,
rather than loading only some of the libraries.

**3. The generated `NativeLibraryLoader` loads them, on the first call** (by default; see below to take it over).
Each API method starts with a check
that costs a volatile read once the libraries are loaded. The first call loads them all, in the order of
`libraries.txt`, then checks the struct layouts ([Layout check](#layout-check)). It is thread-safe and runs once.
Constants and value classes do not need the libraries, and using them loads nothing.

The loader loads each library by its full path, with `System.load`. A library loaded first is what the dynamic
linker gives to the libraries loaded after it that need it (it matches their DT_NEEDED entry with its SONAME), so
nothing is searched for. It never calls `System.loadLibrary`, so nothing comes from `java.library.path` or the
system's library folders, other than the system's own libraries. The libraries come from the first of:

1. **The folder in `DEVREG_LIBRARY_DIR`** (the environment variable, or a system property of that name, which
   wins), when it is set. All the libraries must be there, under the names above, and so must the additional
   files. A missing one is an error, not a reason to look elsewhere. The name is `<PROVIDERLIBRARY>_LIBRARY_DIR`
   by default; `libraryDirVariable` sets another.
2. **The jar**, when it has a folder for the machine the JVM runs on (`linux-x86_64`, or `linux-aarch64` for a jar
   built on one). The libraries and additional files are copied into a new folder that only the current user can
   read, in `java.io.tmpdir`. `-Dnative-to-ffm.extract.dir=/some/dir` puts it elsewhere, for a `/tmp` mounted
   `noexec`. The folder is deleted when the JVM exits. A JVM that is killed or crashes cannot delete its own, so
   each JVM holds a lock on its folder while it runs. The next JVM that extracts deletes the folders whose lock is
   free.
3. **The paths the libraries had when the API was generated**, with `bundleNativeLibraries` false: for a build
   that runs where it was built.

**When it fails**, the first call throws an `UnsatisfiedLinkError` that says which library, from where, and what to
set. Every later call throws it again, with the first one as its cause: no `ExceptionInInitializerError`, and no
`NoClassDefFoundError` that hides the reason. For example:

```
no native libraries for linux-aarch64: the jar has none for it (com/example/devices/native/linux-aarch64/), and
DEVREG_LIBRARY_DIR is not set. Set it to the folder with libdevutil.so.2, libdevcore.so.1, libdevreg.so, libdevreg_safe.so.

cannot load libdevcore.so.1 (2 of 4, from the jar (/tmp/native-to-ffm-4711-...)): ... libtbb.so.12: cannot open
shared object file: No such file or directory. A library it needs is neither bundled nor on this machine: ...
```

**To see it work**, set `-Dnative-to-ffm.verbose=true`. It logs each library as it is loaded (with
`System.Logger`, at INFO; without the property, at DEBUG):

```
INFO: native-to-ffm: loaded /tmp/native-to-ffm-4711-.../libdevutil.so.2
INFO: native-to-ffm: loaded /tmp/native-to-ffm-4711-.../libdevcore.so.1
INFO: native-to-ffm: loaded /tmp/native-to-ffm-4711-.../libdevreg.so
INFO: native-to-ffm: loaded /tmp/native-to-ffm-4711-.../libdevreg_safe.so
INFO: native-to-ffm: loaded libdevutil.so.2, libdevcore.so.1, libdevreg.so, libdevreg_safe.so from the jar (...) in 41 ms
```

**Automatic loading is the default; the application can take it over.** `NativeLibraries` (in
`<basePackage>.runtime`) is for an application that wants to decide when the libraries load, from where, or
whether the API may load them by itself:

```java
NativeLibraries.load();                              // now: at start-up, to fail early and keep the first call fast
NativeLibraries.load(Path.of("/opt/devices/lib"));   // from a folder of its own: every library in names() must be there
NativeLibraries.isLoaded();  NativeLibraries.names();  NativeLibraries.source();
```

Automatic loading can be turned off, and then nothing loads until the application calls `load()` or
`load(folder)`. A call into the API before that throws an `IllegalStateException` that says so:

| where | how | who decides |
|---|---|---|
| build | `<autoLoadNativeLibraries>false</autoLoadNativeLibraries>` (or `-Dnative-to-ffm.autoLoadNativeLibraries=false`) | the bindings project: its jar waits for `load()` |
| run | `-Dcom.example.devices.autoLoadNativeLibraries=false` (or `=true`), the base package + `.autoLoadNativeLibraries` | the application: wins over the build's choice |

```
IllegalStateException: the native libraries are not loaded, and automatic loading is off
(-Dcom.example.devices.autoLoadNativeLibraries=false): call NativeLibraries.load(), or NativeLibraries.load(folder),
before the first call into the API
```

The libraries load once: `load()` after they are loaded does nothing, and `load(folder)` from another folder is an
`IllegalStateException` (a library cannot be unloaded). An explicit `load` that fails can be tried again; a failed
automatic load is remembered, as above.

**What stays the system's.** The system's own libraries (`libstdc++`, `libc`, `libm`, `libgcc_s`) are not bundled:
the machine that runs the application needs them, as for any C++ program built with that compiler. A dependency
without a SONAME is bundled, but the dynamic linker cannot match it to the library that needs it. The build warns
about it: ask the provider for a library linked with `-Wl,-soname`.

**One architecture per build.** The jar carries the libraries of the machine it was built on (`linux-x86_64`),
because the safe wrapper is compiled there.

## Additional files

Files that should travel with the native libraries go into `additionalFiles`: configuration files, licences,
data tables the provider library reads. Each entry is a file or a folder, relative to the project:

```xml
<additionalFiles>
    <additionalFile>config/registry.cfg</additionalFile>     <!-- named registry.cfg -->
    <additionalFile>calibration</additionalFile>             <!-- everything in it: calibration/lidar.csv, ... -->
</additionalFiles>
```

They go into the jar (`com/example/devices/native/files/`), and at run time they are where the libraries are:
copied out of the jar into the same temporary folder, before the libraries are loaded, so a provider library that
reads files next to itself finds them. In the folder `DEVREG_LIBRARY_DIR` names, they must be there too. With
`bundleNativeLibraries` false, they stay where they are. Java gets their path from `AdditionalFiles`:

```java
Path config = AdditionalFiles.path("registry.cfg");      // loads the libraries first, if no API class has
List<String> all = AdditionalFiles.names();               // [registry.cfg, calibration/lidar.csv]
```

An entry can also be a comma-separated list, so the files can be a property that the build command sets:

```xml
<properties>
    <additional.files>${project.basedir}/config/registry.cfg</additional.files>
</properties>
...
<additionalFiles>${additional.files}</additionalFiles>
```

```sh
mvn install -Dadditional.files=/etc/devices/site.cfg,/etc/devices/calibration
```

A name that is not one of them is an `IllegalArgumentException`; a file missing from the folder the variable names
is an `IllegalStateException`. Files that only the application reads, and not with the native libraries, belong in
the project's ordinary resources (`src/main/resources`) instead.

## Hiding the jextract bindings

The API classes call jextract's bindings (`<basePackage>.ffi`), and those are public Java classes: on the class
path, any code can call `safe_updateRegistry` directly, with raw `MemorySegment`s, and skip everything the API
checks. Java has no visibility between packages other than `public`, but a **module** decides which of its
packages other code can see. So by default the plugin writes this `module-info.java` next to the API (the
module's name is `moduleName`, by default the `basePackage`; `generateModuleInfo` false writes none):

```java
module com.example.devices {
    exports com.example.devices.api;        // RegistryApi, DeviceRegistryTypes
    exports com.example.devices.types;      // Camera, Lidar, Radar, Point, Health
    exports com.example.devices.runtime;    // NativeArray, Ref, SafeWrapper, SafeError, ...
}                                           // not .internal, not .ffi
```

Code outside the module then gets a compile error for the jextract package, and an `IllegalAccessError` if it
reaches it at run time some other way:

```
error: package com.example.devices.ffi is not visible
  (package com.example.devices.ffi is declared in module com.example.devices, which does not export it)
```

The rule holds only where the API jar is used **as a module, from the module path**:

| the application | the jextract package |
|---|---|
| is a module: `module app { requires com.example.devices; }` (Maven then uses the module path) | hidden |
| is not a module, run with `--module-path api.jar --add-modules com.example.devices` | hidden |
| is not a module, the API jar on the class path (Maven's default for a non-modular project) | visible: `module-info.class` is ignored there |

So the application should be a module too. With modules, native access can also be granted per module, rather
than to everything on the class path: `--enable-native-access=com.example.devices` for the API, plus the
application's module if it calls restricted methods itself (`MemorySegment.reinterpret`, say).

White-box tests that call the jextract bindings on purpose say so with an explicit opt-in, at compile time and at
run time: `--add-exports com.example.devices/com.example.devices.ffi=<the test's module>`.

Set `generateModuleInfo` to false if the project that holds the bindings has a `module-info.java` of its own:
add `exports` for `.api`, `.types` and `.runtime` to it, and do not export `.internal` or `.ffi`.

## Layout check

Java reads and writes structs with the layouts jextract computed from the C views; C++ with its own. They are
compared twice.

**At build time.** CppToC writes `<name>_layouts.cpp`, a program that only prints each struct's `sizeof`,
`alignof` and field offsets (it includes the provider's headers; no provider code is linked or run). The goal
compiles it with the safe wrapper's compiler, includes, defines and options, runs it, and RecordGen compares the
result with jextract's layouts. A difference stops the build:

```
[ERROR] RecordGen: the C views lay out 1 struct differently from the C++ compiler, so Java would read and write the wrong bytes:
  struct Config: sizeof is 24 in C++, 8 in the C view; alignof is 8 in C++, 4 in the C view
The C++ compiler sees something jextract does not: a define (give it in providerDefines, ...), an option that
changes layouts (-m32, -fpack-struct), a #pragma or attribute the C view lost, or another header. ...
```

A struct C++ aligns more strictly than jextract (`alignas(16)`, `aligned(8)`: jextract keeps the size and the
offsets, not the larger alignment) gets the larger alignment in its `LAYOUT`, so Java allocates it aligned. A
struct with `#if` inside is compared by `sizeof` and `alignof` (its fields depend on the defines). If the program
cannot be built or run (a header that needs more than its include folders, a build folder mounted `noexec`), the
build warns and goes on: the check at the first call still runs.

**At the first call.** After loading the libraries, `SafeCalls` compares every struct's Java layout with what the
safe wrapper library reports (`safe_layout_*`). A difference throws a `LinkageError` before any call is made:

```
struct Camera does not match the C++ layout; model is at offset 20 in C++, 18 in Java.
Regenerate the bindings from the provider's current header.
```

That catches a provider library or header that changed after the build, and bindings run with another build's
libraries.

## Deploying

What the machine that runs the application needs, and what to know about running there.

* **A JDK 25 and native access.** Run with `--enable-native-access=<the bindings' module>` (module path) or
  `--enable-native-access=ALL-UNNAMED` (class path). Without it, JDK 25 prints a warning when the libraries load,
  and later JDKs will refuse to load them. A library jar cannot grant this for the application: the launcher's
  command line does, or the `Enable-Native-Access: ALL-UNNAMED` manifest entry of an executable jar.
* **A system as new as the build machine's.** The safe wrapper is compiled on the build machine, against its
  glibc and libstdc++; the provider's libraries were compiled against the provider's. The build log says what
  the jar needs, and `libraries.txt` in the jar keeps it:

  ```
  [INFO] runs where the system has at least: GLIBC_2.34, GLIBCXX_3.4.29, CXXABI_1.3.9, GCC_3.0 (libc.so.6 GLIBC_2.34; ...)
  ```

  An older system fails to load them, with ``version `GLIBC_2.34' not found``. Build the bindings on the oldest
  Linux the application runs on (an old distribution's container image is the usual way).
* **A writable folder for the libraries.** They are copied out of the jar into `java.io.tmpdir`. Where that is
  mounted `noexec`, or the file system is read-only (a locked-down container), set `-Dnative-to-ffm.extract.dir`
  to a writable, executable folder. Or put the libraries into the image (`libraries.txt` names them, in load order)
  and set `<PROVIDERLIBRARY>_LIBRARY_DIR` to that folder: then nothing is extracted.
* **Threads.** The generated API adds no locking: it is as thread-safe as the provider's library. A provider that
  is not thread-safe needs the application to serialize its calls. Calls from virtual threads work. A native call
  pins its virtual thread to the carrier thread for the call's duration, as any FFM call does. The argument memory
  is borrowed from a small pool, so it does not grow with the number of virtual threads.
* **Several bindings jars in one JVM.** Each API calls its own safe wrapper library: jextract's bindings look the
  functions up in that library alone (`NativeLibraryLoader.SYMBOLS`), so two vendors' jars on one class path do
  not call each other's `safe_*` functions.
* **One version of a native library per process.** The dynamic linker gives a library's DT_NEEDED entry the
  first library loaded with that name, whichever class loader or jar loaded it. So two versions of the same
  bindings in one JVM (two class loaders: a redeploy, two web applications) cannot both work, and the loader
  says so instead of letting the second one call the first one's library: `UnsatisfiedLinkError: libdevreg.so is
  loaded in this process already, from ..., and that is another version of it ... One version of a native library
  per process`. The same jar in two class loaders is fine (the same content), and so are two jars that bundle the
  same version of a dependency. A dependency the system loaded already (from outside any bindings jar: the
  system's `libz.so.1`, say) is a warning, not an error: the provider gets that one, as the same SONAME promises a
  compatible library. Restart the JVM to switch versions (application servers: a full restart, not a redeploy).
* **Jars for several architectures.** A jar has the libraries of the architecture it was built on
  (`native/linux-x86_64/`). To serve several, build on each and merge their `native/linux-<arch>/` folders into one
  jar: the builds of the same headers have the same API id (`# api ...` in each `libraries.txt`), which the API
  classes check, so the dependencies may differ by architecture but a folder from another generation is refused.

## Troubleshooting

| what you see | why | what to do |
|---|---|---|
| `...GenerateMojo has been compiled by a more recent version of the Java Runtime (class file version 69.0)` | Maven runs on a JDK older than 25 | set `JAVA_HOME` to a JDK 25 for Maven |
| `cannot run jextract 'jextract'` | jextract is not on the `PATH` | `-Djextract.executable=/opt/jextract-25/bin/jextract` |
| `set providerDir: ...` | no provider folder configured | `<providerDir>` (headers in `include/`, the library in `lib/`) |
| `several libraries in ... that no other library there needs (liba.so, libb.so)` | the provider ships more than one top library | `<providerLibrary>` (the one the headers declare) |
| build warning: `libfoo.so.2 (needed by ...) is neither in the provider's folders nor in this machine's library folders` | a dependency the provider did not ship next to its library | put it into the library folder, or `<providerLibrarySearchDirs>` |
| ``UnsatisfiedLinkError: ... version `GLIBC_2.34' not found`` | the runtime system is older than the build's (see the build's "runs where the system has at least") | build on an older Linux, or run on a newer one |
| `UnsatisfiedLinkError: ... cannot open shared object file` | a library the provider needs is neither bundled nor installed | install it, or put it into the provider's folder and rebuild |
| `UnsatisfiedLinkError: no native libraries for linux-aarch64` | the jar was built on another architecture | build the bindings on that architecture |
| `UnsatisfiedLinkError: ... the jar mixes two builds; rebuild it` | the jar's `libraries.txt` comes from another generation than its classes (a partial or mixed build; its `# api` id differs) | `mvn clean package` |
| `UnsatisfiedLinkError: libfoo.so is loaded in this process already, from ..., and that is another version of it` | two versions of the bindings (or of a library two jars bundle) in one JVM: two class loaders, a redeploy | one version per JVM: restart it (see [Deploying](#deploying)) |
| build error: `the C views lay out 1 struct differently from the C++ compiler` | the C++ compiler sees a define or option jextract does not, or a layout the C view lost | the define in `providerDefines`, not `safeWrapperCompilerOptions`; see [Layout check](#layout-check) |
| build warning: `the layout probe ... does not compile` | the provider's headers cannot be compiled on their own with the include folders given | add the missing include folders; the check at the first call still runs |
| build warning: `struct X is opaque in C (has bit-fields ...)` | Java cannot read or write bit-fields | Java gets a handle class for it (pointers only; see [Handles](#handles)) |
| `IllegalArgumentException: no Mode constant has the value 7` | the provider returns an enum value the bindings do not know (a newer provider) | regenerate the bindings from its headers; struct fields keep the value (`getModeValue()`) |
| `IllegalStateException: the native libraries are not loaded, and automatic loading is off` | `autoLoadNativeLibraries` false, or `-D<base>.autoLoadNativeLibraries=false` | call `NativeLibraries.load()` first, or turn automatic loading on |
| `WARNING: A restricted method in java.lang.System has been called` | native access not enabled | `--enable-native-access=...` (see [Deploying](#deploying)) |
| `LinkageError: struct ... layout differs` | the headers do not match the library, or a packing pragma the C view lost | see [Layout check](#layout-check) |

`-Dnative-to-ffm.verbose=true` logs where each library loads from. At build time, the first log lines show every
default the goal chose.

## Performance

Measured with a 14-parameter function like `updateRegistry` (three structs by reference, three arrays of 500,
in/out pointers), JDK 25 on a 2-core cloud VM:

* **The safe wrapper costs about 30 ns per call**: one more native call, the NULL checks, the arguments passed
  on. `try`/`catch` costs nothing when nothing is thrown (zero-cost exceptions).
* **The Java API costs about 200 ns per call** on top: the three structs are copied into native memory and the
  in/out parameters read back. Arguments go into a per-thread bump-allocated scratch buffer, released when the
  call returns: no `Arena`, `malloc` or `free` per call.
* **Arrays**: a `NativeArray` is passed without copying. `get(i)` reads straight from memory into the object; for
  hot loops over one field, `Camera.weightAt(cameras, i)` is a single memory read (~1 ns, the same as raw FFM).
  Writing a struct allocates nothing (its pointer fields are addresses); what `toPointer(array.allocator())`
  copies is carved out of 64 KB chunks of the array's arena.
* **Big structs**: HotSpot never JIT-compiles a method over 8000 bytes of bytecode, so for structs with more than
  32 fields the per-field code is split into methods of 32 fields (for a 402-field struct: passing it 15x faster,
  reading it 9x faster than one big method).
* **Startup**: on the first call, the libraries are copied out of the jar and loaded (tens of milliseconds for
  small libraries; it grows with their size), and the layout check makes one native call per struct. Later calls
  pay a volatile read.
* **Virtual threads**: 200,000 calls from 200,000 virtual threads grow the process by about 57 MB, which is the
  heap. A scratch buffer per thread, as platform threads keep, would have added about 400 MB of native memory
  that only the garbage collector frees.
* **Builds**: when nothing it is generated from has changed, the goal skips the generation (see
  [Parameters](#parameters)): an unchanged build costs what Maven costs (1.5 s instead of about 4 s for the
  fruit store example).

## Compiler

The safe wrapper catches the provider's exceptions as `std::exception`, which only works when both libraries use
the same C++ runtime: build it with the compiler family the provider used (GCC, or Clang with the same standard
library: libstdc++ or libc++). With a different runtime, `catch (const std::exception&)` does not match the
provider's exceptions: at best `catch (...)` gets them, reported as `SAFE_UNKNOWN_EXCEPTION` without a message.

The compiler is `$CXX`, else `c++`; `-Dnative-to-ffm.compiler=clang++` (or `safeWrapperCompiler`) chooses another.
The command is `c++ -std=c++17 -O2 -fPIC -shared -Wl,--no-undefined`, then `-D` for each of `providerDefines` and
`safeWrapperCompilerOptions` as they are, with two rpaths: `$ORIGIN` (where the jar puts both libraries) and
`$ORIGIN/<the provider library's folder>`. The build log shows it in full. The same compiler, with the same
includes, defines and options, builds and runs the [layout probe](#layout-check).

## Air-gapped environments

The plugin is **one jar with no dependencies**: the generators, the Java runtime classes and the C++ runtime they
copy into their output, and the plugin descriptor. The only classes outside the JDK it uses are Maven's own API
(`maven-plugin-api`, `maven-core`, `maven-model`), which the Maven that runs it provides: they are `provided`
dependencies, and Maven does not look for them in a repository. The build keeps it that way: an enforcer rule
fails it if a dependency with another scope is added.

To use it in a network without access to Maven Central, build it outside (`mvn package`), and take in two files:

| file | |
|---|---|
| `target/native-to-ffm-bindings-generator-<version>.jar` | the plugin |
| `pom.xml` | its POM: no parent, nothing to resolve |

Then install them in the air-gapped network, in one of three ways:

* **A repository manager** (Nexus, Artifactory): upload the two files as `io.nativeffm:native-to-ffm-bindings-generator:<version>`,
  or `mvn deploy:deploy-file -Dfile=<jar> -DpomFile=pom.xml -Durl=<repository> -DrepositoryId=<id>`.
* **A local repository, with Maven**: `mvn install:install-file -Dfile=<jar> -DpomFile=pom.xml`.
* **A local repository, with nothing else**: `install-offline.sh <jar> pom.xml [repository]` copies them into the
  repository's folder layout (default `~/.m2/repository`).

Maven then runs the plugin offline (`mvn -o`) with only those two files in its repository: nothing else is
downloaded. Prefer a release version (no `-SNAPSHOT`) for what you take in.

What the machine that runs the plugin needs besides it are tools, not Maven artifacts: JDK 25, jextract (an
archive from https://jdk.java.net/jextract: unpack it, and point `jextract.executable` at it), and a C++ compiler.
The project that uses the plugin also needs its usual Maven plugins (compiler, resources, jar, ...) in the
air-gapped repository, as any Maven build does. The application that uses the generated jar needs only that jar
and a JDK: the native libraries are in it.

## Building and testing the plugin

```sh
mvn install                                                       # the plugin, into the local repository
./install-offline.sh target/native-to-ffm-bindings-generator-1.0.0-SNAPSHOT.jar pom.xml   # the same, without Maven
JAVA=/path/to/jdk-25/bin/java JEXTRACT=/path/to/jextract src/test/all.sh    # every test: the four below
```

`all.sh` runs, in order: `golden.sh`, which runs the generators on every sample and test header and compares
everything they write with `src/test/expected/` (with each case's layout probe compiled by `c++`); `exceptions.sh`,
which throws every kind of exception through a compiled safe wrapper; `samples.sh`, which runs the goal in Maven
on the samples with their minimal configuration (and runs one sample's application from its jar); and
`runtime.sh`, which runs generated bindings where one jar on one class path is not the whole story: two vendors'
jars together, two versions of one in two class loaders, packed and aligned structs, unknown enum values, a
struct argument bigger than the scratch memory, a define the C++ compiler alone gets (the build must stop), a
provider shipped as `libfoo.so.1` only with its own libstdc++. `samples.sh` and `runtime.sh` need the plugin
installed. How the plugin works, and how to review
a change, is in `DESIGN.md`; for an AI agent working on the code, `AGENTS.md` and the skill in
`.claude/skills/native-to-ffm-generator/` are the starting point.

The generators also run without Maven: `java -cp target/classes io.nativeffm.cpptoc.CppToC --help` and
`io.nativeffm.recordgen.RecordGen --help`.
