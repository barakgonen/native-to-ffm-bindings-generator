# Sample: a provider library that needs more libraries

The provider ships three libraries, the way vendors do: versioned SONAMEs, symbolic links, and no rpath, so on
their own they find each other only through `LD_LIBRARY_PATH`.

```
include/telemetry.hpp              the API: mean(const Reading&), calibrated(double), TELEMETRY_MAX_SAMPLES
lib/libtelemetry.so                the provider library            needs libtelemetry_math.so.1
lib/libtelemetry_math.so.1.4.0     SONAME libtelemetry_math.so.1   needs libtelemetry_base.so.2
lib/libtelemetry_math.so.1, lib/libtelemetry_math.so               symbolic links
lib/libtelemetry_base.so.2         SONAME libtelemetry_base.so.2   throws std::invalid_argument for a bad count
```

`lib/` is built by `./build-provider.sh` from `provider-src/` (a stand-in for the vendor's binaries).

`pom.xml` sets only `providerDir`. The goal finds the other two libraries itself, from the DT_NEEDED entries, and
bundles them in load order:

```
[INFO] provider library: .../lib/libtelemetry.so (the lib*.so in lib/ that no other library there needs)
[INFO] native libraries, in load order: libtelemetry_base.so.2, libtelemetry_math.so.1, libtelemetry.so, libtelemetry_safe.so; from the system: libstdc++.so.6, libgcc_s.so.1, libc.so.6
```

`app/Main.java` is an application of the bindings: plain Java, with no library names, no loading and no paths. It
runs from the jar with the provider's folder gone and no `LD_LIBRARY_PATH`:

```
max samples: 16
mean: 3.0
calibrated: 3.0
error: mean: std::invalid_argument: count 99 is not 1..16 (SAFE_CPP_EXCEPTION)
```

The libraries load by themselves on the first call. An application that wants to load them itself turns that off
and calls `NativeLibraries.load(folder)` (`Main manual <folder>`):

```
java -Dio.nativeffm.samples.telemetry.autoLoadNativeLibraries=false ... Main manual /opt/telemetry/lib
```

`src/test/samples.sh` builds and runs all of this, and checks the order the libraries load in
(`-Dnative-to-ffm.verbose=true`). To see what a provider library needs without a build:

```sh
java -cp native-to-ffm-bindings-generator-1.0.0-SNAPSHOT.jar io.nativeffm.elf.LoadOrder lib/libtelemetry.so
```
