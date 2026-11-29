package io.nativeffm.cpptoc;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Compiles the safe wrapper (CppToC's &lt;name&gt;_safe.cpp) into a shared library linked to the provider's library.
 * <pre>
 * usage: java io.nativeffm.cpptoc.BuildSafeLib --source &lt;file.cpp&gt; --include &lt;dir&gt;[,...] --provider-lib-dir &lt;dir&gt;
 *                                 --provider-lib &lt;name&gt; --out &lt;dir&gt; --name &lt;name&gt; [--cxx &lt;compiler&gt;]
 *                                 [--rpath-link &lt;dir&gt;[,...]]  (where the provider library's dependencies are)
 *                                 [--force true]  (rebuild even when up to date)
 *                                 [--provider-lib-file libfoo.so.1]  (the file, when it is not lib&lt;name&gt;.so)
 *                                 [--cxx-option &lt;option&gt;]...  (more compiler options: -DNAME, -std=c++20, ...)
 *                                 [--layouts &lt;name&gt;_layouts.cpp]  (CppToC's layout probe: compiled and run too)
 * </pre>
 * Linux only: {@code c++ -shared} (libdevreg_safe.so), with two rpaths: $ORIGIN-relative to the provider's library,
 * and $ORIGIN itself, where a bindings jar puts both libraries.
 * <p>
 * Use the compiler family and C++ runtime the provider's library was built with: only then can the safe wrapper catch
 * the provider's exceptions as std::exception. Skips the build when the library is newer than its inputs and was built with the same command
 * (kept next to it, in &lt;library&gt;.command).
 * <p>
 * With --layouts it also compiles CppToC's layout probe, with the same compiler, includes and options, into a
 * program, runs it, and writes what it prints (each struct's sizeof, alignof and field offsets, as this compiler
 * lays them out) to &lt;out&gt;/&lt;name&gt;_layouts.txt, for RecordGen --layouts. The probe includes the provider's
 * headers only: no provider code is linked or run. If it cannot be built or run, that is a warning: the check at
 * the first call still runs.
 */
public final class BuildSafeLib {

    public static void main(String[] args) throws IOException, InterruptedException {
        try {
            run(args, System.out::println);
        } catch (Fail e) {
            System.err.println("BuildSafeLib: " + e.getMessage());
            System.exit(1);
        }
    }

    /**
     * Builds the library, unless it is newer than its inputs (the Maven plugin calls this too).
     *
     * @param info the compiler's command line and output
     * @throws Fail for a missing input, a compiler that cannot be run, or a failed compilation
     */
    public static void run(String[] args, Consumer<String> info) throws IOException, InterruptedException {
        run(args, info, w -> info.accept("warning: " + w));
    }

    /** Like {@link #run(String[], Consumer)}, with the warnings apart. */
    public static void run(String[] args, Consumer<String> info, Consumer<String> warn) throws IOException, InterruptedException {
        Path source = null, providerLibDir = null, out = null, layouts = null;
        List<Path> includes = new ArrayList<>(), linkDirs = new ArrayList<>();
        String providerLib = null, providerLibFile = null, name = null, cxx = null;
        List<String> cxxOptions = new ArrayList<>();
        boolean force = false;
        for (int i = 0; i < args.length; i++) {
            String v = i + 1 < args.length ? args[i + 1] : null;
            switch (args[i]) {
                case "--source" -> source = Path.of(v);
                case "--include" -> {
                    for (String d : v.split(",")) if (!d.isBlank()) includes.add(Path.of(d.strip()));
                }
                case "--provider-lib-dir" -> providerLibDir = Path.of(v);
                case "--provider-lib" -> providerLib = v;
                case "--provider-lib-file" -> providerLibFile = v;
                case "--cxx-option" -> cxxOptions.add(v);
                case "--out" -> out = Path.of(v);
                case "--name" -> name = v;
                case "--cxx" -> cxx = v;
                case "--layouts" -> layouts = Path.of(v);
                case "--force" -> force = Boolean.parseBoolean(v);
                case "--rpath-link" -> {
                    for (String d : v.split(",")) if (!d.isBlank()) linkDirs.add(Path.of(d.strip()));
                }
                default -> throw new Fail("unknown option " + args[i]);
            }
            i++;
        }
        if (source == null || providerLibDir == null || providerLib == null || out == null || name == null) {
            throw new Fail("--source, --provider-lib-dir, --provider-lib, --out and --name are required");
        }
        if (cxx == null || cxx.isBlank()) cxx = System.getenv().getOrDefault("CXX", "c++");

        Path lib = out.resolve("lib" + name + ".so");
        // the provider library's file: lib<name>.so, or the one given (libfoo.so.1, for SDKs without the link)
        Path providerFile = providerLibDir.resolve(providerLibFile != null ? providerLibFile : "lib" + providerLib + ".so");
        if (!Files.isRegularFile(source)) throw new Fail("no safe wrapper source " + source + " (run CppToC first)");
        if (!Files.isRegularFile(providerFile)) throw new Fail("no provider library " + providerFile);
        List<Path> inputs = new ArrayList<>(List.of(source, providerFile));
        for (Path d : includes) {
            try (Stream<Path> w = Files.walk(d)) {
                w.filter(Files::isRegularFile).forEach(inputs::add);
            }
        }

        String rel = out.toAbsolutePath().normalize().relativize(providerLibDir.toAbsolutePath().normalize()).toString();
        List<String> cmd = new ArrayList<>(List.of(cxx, "-std=c++17", "-O2", "-Wall", "-fPIC"));
        for (Path d : includes) cmd.add("-I" + d.toAbsolutePath());
        cmd.addAll(cxxOptions);                                     // after the defaults: -std=c++20 wins over c++17
        // --no-undefined: a provider function the library does not export fails here, not at run time.
        // -rpath-link: where the linker finds the libraries the provider library needs (they are not linked in)
        if (linkDirs.isEmpty()) linkDirs.add(providerLibDir);
        cmd.addAll(List.of("-shared", "-Wl,--no-undefined", "-Wl,-rpath,$ORIGIN/" + rel, "-Wl,-rpath,$ORIGIN",
                "-Wl,-rpath-link," + String.join(":", linkDirs.stream().map(d -> d.toAbsolutePath().toString()).toList()),
                "-o", lib.toAbsolutePath().toString(), source.toAbsolutePath().toString(),
                "-L" + providerLibDir.toAbsolutePath(), "-l:" + providerFile.getFileName()));
        if (layouts != null) probeLayouts(cxx, includes, cxxOptions, layouts, out, inputs, force, info, warn);
        Path stamp = out.resolve(lib.getFileName() + ".command");
        // the command, and which compiler it really runs (another c++ first on the PATH is another compiler)
        String command = String.join(" ", cmd) + "\n# compiler: " + resolve(cxx);
        if (!force && upToDate(lib, inputs) && Files.isRegularFile(stamp) && Files.readString(stamp).equals(command)) {
            info.accept("BuildSafeLib: " + lib + " is up to date");
            return;
        }
        Files.createDirectories(out);
        Files.deleteIfExists(stamp);
        info.accept("BuildSafeLib: " + String.join(" ", cmd));
        Process p;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new Fail("cannot run the C++ compiler '" + cxx + "' (" + e.getMessage() + "): install one, or choose another"
                    + " (--cxx; in Maven -Dnative-to-ffm.compiler=...)");
        }
        try (BufferedReader output = p.inputReader()) {
            output.lines().forEach(info);
        }
        int exit = p.waitFor();
        if (exit != 0) throw new Fail("the C++ compiler failed (exit code " + exit + ")");
        Files.writeString(stamp, command);
        info.accept("BuildSafeLib: built " + lib);
    }

    /** Where {@code --layouts <dir>/wire_layouts.cpp} writes the layouts: &lt;out&gt;/wire_layouts.txt. */
    public static Path layoutsFile(Path out, Path probeSource) {
        String n = probeSource.getFileName().toString();
        return out.resolve((n.endsWith(".cpp") ? n.substring(0, n.length() - 4) : n) + ".txt");
    }

    /** Compiles and runs the layout probe (see the class comment), unless its output is up to date. */
    private static void probeLayouts(String cxx, List<Path> includes, List<String> cxxOptions, Path probe, Path out,
                                     List<Path> libInputs, boolean force, Consumer<String> info, Consumer<String> warn)
            throws IOException, InterruptedException {
        Path txt = layoutsFile(out, probe), exe = out.resolve(txt.getFileName().toString().replaceAll("\\.txt$", ""));
        Path stamp = out.resolve(txt.getFileName() + ".command");
        if (!Files.isRegularFile(probe)) throw new Fail("no layout probe " + probe + " (run CppToC first)");
        List<String> cmd = new ArrayList<>(List.of(cxx, "-std=c++17"));
        for (Path d : includes) cmd.add("-I" + d.toAbsolutePath());
        cmd.addAll(cxxOptions);                                     // -m32, -fpack-struct, -DNAME: they change layouts
        cmd.addAll(List.of("-w", "-o", exe.toAbsolutePath().toString(), probe.toAbsolutePath().toString()));
        String command = String.join(" ", cmd) + "\n# compiler: " + resolve(cxx);
        List<Path> inputs = new ArrayList<>(libInputs);
        inputs.set(0, probe);                                       // the probe, not the safe wrapper source
        if (!force && upToDate(txt, inputs) && Files.isRegularFile(stamp) && Files.readString(stamp).equals(command)) return;
        Files.createDirectories(out);
        Files.deleteIfExists(stamp);
        Files.deleteIfExists(txt);                                  // RecordGen must not compare with old layouts
        String skipped = ": the struct layouts are not compared at build time (the check at the first call still runs)";
        StringBuilder output = new StringBuilder();
        int exit;
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            try (BufferedReader r = p.inputReader()) {
                r.lines().forEach(l -> output.append(l).append('\n'));
            }
            exit = p.waitFor();
        } catch (IOException e) {
            warn.accept("cannot run the C++ compiler for the layout probe (" + e.getMessage() + ")" + skipped);
            return;
        }
        if (exit != 0) {
            warn.accept("the layout probe " + probe.getFileName() + " does not compile (exit code " + exit + ")" + skipped
                    + "\n" + output.toString().strip());
            return;
        }
        Process run;
        try {
            run = new ProcessBuilder(exe.toAbsolutePath().toString()).redirectOutput(txt.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {                                   // a build folder mounted noexec
            Files.deleteIfExists(exe);
            warn.accept("cannot run the layout probe " + exe + " (" + e.getMessage() + ")" + skipped);
            return;
        }
        boolean done = run.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
        if (!done) run.destroyForcibly().waitFor();
        Files.deleteIfExists(exe);
        if (!done || run.exitValue() != 0) {
            Files.deleteIfExists(txt);
            warn.accept("the layout probe " + exe.getFileName() + " failed (" + (done ? "exit code " + run.exitValue()
                    : "no answer in 60 s") + ")" + skipped);
            return;
        }
        Files.writeString(stamp, command);
        info.accept("BuildSafeLib: struct layouts of the C++ compiler in " + txt);
    }

    /** The compiler that {@code cxx} runs: its real path, size and time (or the name, if it is not found). */
    public static String resolve(String cxx) throws IOException {
        Path found = null;
        if (cxx.contains("/")) {
            found = Path.of(cxx);
        } else {
            for (String d : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
                if (!d.isBlank() && Files.isExecutable(Path.of(d, cxx))) {
                    found = Path.of(d, cxx);
                    break;
                }
            }
        }
        if (found == null || !Files.exists(found)) return cxx;
        Path real = found.toRealPath();
        return real + " " + Files.size(real) + " " + Files.getLastModifiedTime(real).toMillis();
    }

    private static boolean upToDate(Path lib, List<Path> inputs) throws IOException {
        if (!Files.isRegularFile(lib)) return false;
        FileTime built = Files.getLastModifiedTime(lib);
        for (Path in : inputs) if (Files.getLastModifiedTime(in).compareTo(built) > 0) return false;
        return true;
    }
}
