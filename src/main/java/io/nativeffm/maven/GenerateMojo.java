package io.nativeffm.maven;

import io.nativeffm.cpptoc.BuildSafeLib;
import io.nativeffm.cpptoc.CppToC;
import io.nativeffm.cpptoc.Fail;
import io.nativeffm.elf.ElfFile;
import io.nativeffm.elf.LoadOrder;
import io.nativeffm.recordgen.GenException;
import io.nativeffm.recordgen.RecordGen;
import org.apache.maven.model.Resource;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

import javax.lang.model.SourceVersion;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Generates a Java API for a provider's C++ shared library (Linux), and puts the library into the jar with it.
 * <p>
 * <b>What a project sets:</b> {@code providerDir}, the provider's root folder (headers in {@code include/}, the library
 * in {@code lib/}); {@code providerHeaders}, if not every header is to be bridged; {@code providerArrayParameters}, if
 * some pointer parameters point to arrays. Everything else has a default, printed at the start of the goal's output;
 * each parameter below says what its default is, and can be set to change it.
 * <p>
 * The goal runs five steps (see DESIGN.md):
 * <ol>
 *   <li>CppToC: the provider headers -&gt; C views of them, the safe wrapper's source (C++) and the model, in
 *       {@code safeWrapperDirectory};</li>
 *   <li>BuildSafeLib: the safe wrapper -&gt; its shared library, linked to the provider library, in
 *       {@code safeWrapperLibraryDir};</li>
 *   <li>with {@code bundleNativeLibraries}: the libraries and the {@code additionalFiles} -&gt; the project's
 *       resources ({@code <basePackage>/native/}), so the jar carries them and the API loads them from it;</li>
 *   <li>jextract: the safe wrapper's header -&gt; low-level FFM bindings, in {@code jextractOutputDirectory}
 *       ({@code <basePackage>.ffi});</li>
 *   <li>RecordGen: the model and the FFM bindings -&gt; the Java API, in {@code apiOutputDirectory}:
 *       {@code <basePackage>.api} (a class per header), {@code .types} (a class per struct, an enum per enum),
 *       {@code .runtime} (what they are used with) and {@code .internal} (what they share).</li>
 * </ol>
 * Both Java folders are added to the project's sources, so the project's normal compile step compiles them.
 */
@Mojo(name = "generate", defaultPhase = LifecyclePhase.GENERATE_SOURCES, threadSafe = true)
public class GenerateMojo extends AbstractMojo {

    // ==== What a project sets ====

    /**
     * The provider's root folder, as the provider ships it: the headers in {@code include/} (or in the folder itself)
     * and the library in {@code lib/linux-<arch>/}, {@code lib/} or the folder itself, the first that exists.
     * {@code providerIncludeDirs} and {@code providerLibraryDir} override the two. On the command line:
     * {@code -Dnative-to-ffm.providerDir=/opt/vendor-sdk}.
     */
    @Parameter(property = "native-to-ffm.providerDir")
    private File providerDir;

    /**
     * The provider headers to bridge to Java, each {@code header[=JavaClass]}: relative to an include folder, globs
     * allowed. A header's functions and constants go into its Java class (default: the header's name, with "Api" for
     * headers with functions); its structs and enums get a class each. Default: every header in the include folders
     * (see {@code providerHeaderExcludes}).
     */
    @Parameter
    private List<String> providerHeaders = new ArrayList<>();

    /**
     * The provider functions' pointer parameters that point to arrays, each {@code [function.]param=size} (size: a
     * number or a #define): a C++ declaration cannot say so. The safe wrapper rejects NULL for them; Java takes a
     * NativeArray and checks its size. Default: none (a pointer is a single value, or a {@code Ref}).
     */
    @Parameter
    private List<String> providerArrayParameters = new ArrayList<>();

    // ==== Optional: the provider ====

    /**
     * The provider's include folders: where the bridged headers are, and where the headers they include are looked
     * up (for MATLAB Coder output: the code folder, and extern/include for tmwtypes.h, say). Default:
     * {@code providerDir/include}, or {@code providerDir} if it has no include folder.
     */
    @Parameter
    private List<File> providerIncludeDirs = new ArrayList<>();

    /** With no {@code providerHeaders}: the headers to leave out, as globs (internal/**, *_impl.hpp). Default: none. */
    @Parameter
    private List<String> providerHeaderExcludes = new ArrayList<>();

    /**
     * The folder with the provider library. Default: the first that exists of {@code providerDir/lib/linux-<arch>}
     * (linux-x86_64 on a 64-bit Intel/AMD machine), {@code providerDir/lib}, {@code providerDir}.
     */
    @Parameter
    private File providerLibraryDir;

    /**
     * The provider library's name, without "lib" and ".so": devreg for libdevreg.so. Default: the lib*.so file in
     * {@code providerLibraryDir} that no other library there needs (its dependencies, symbolic links to them and
     * linker scripts do not count); with several such libraries, the build stops and names them.
     * <p>
     * The libraries it needs are found by themselves: its DT_NEEDED entries, and theirs, that are in
     * {@code providerLibraryDir} (or in a folder its $ORIGIN RUNPATH names) are bundled and loaded before it, each
     * after the ones it needs. What it needs from the system (libc, libstdc++...) is left to the system.
     */
    @Parameter
    private String providerLibrary;

    /**
     * More folders where the libraries the provider library needs are, if the provider ships them elsewhere than next
     * to it (lib/thirdparty/, say). Default: none (its own folder, and the folders its $ORIGIN RUNPATH names).
     */
    @Parameter
    private List<File> providerLibrarySearchDirs = new ArrayList<>();

    /**
     * Libraries of the provider that no DT_NEEDED entry names, because the provider library loads them itself (with
     * dlopen): their names without "lib" and ".so", in load order. Bundled, with what they need, and loaded before
     * the provider library. Default: none.
     */
    @Parameter
    private List<String> providerRuntimeLibraries = new ArrayList<>();

    /**
     * The provider's own exception types that do not derive from std::exception, each {@code Type[=member]}, a
     * derived class before its base: vendor::Error=message(), vendor::Fault=code. Java then gets their message, not
     * only their type. Every other exception is caught and reported too. Default: none.
     */
    @Parameter
    private List<String> providerExceptions = new ArrayList<>();

    /**
     * Headers that declare the {@code providerExceptions} types, relative to an include folder, if the bridged
     * headers do not include them. Default: none.
     */
    @Parameter
    private List<String> providerExceptionHeaders = new ArrayList<>();

    // ==== Optional: the Java API and the jar ====

    /**
     * The base package of the Java API. The generated classes go into five packages under it:
     * <ul>
     *   <li>{@code .api}: a class per bridged header, with its functions and constants ({@code FruitApi});</li>
     *   <li>{@code .types}: a value class per struct, an enum per enum ({@code Orange}, {@code Ripeness});</li>
     *   <li>{@code .runtime}: what the API is used with: {@code NativeArray}, {@code Ref}, {@code SafeWrapper} and the
     *       error types, {@code AdditionalFiles};</li>
     *   <li>{@code .internal}: what the generated classes share (not part of the API);</li>
     *   <li>{@code .ffi}: jextract's bindings of the safe wrapper (not part of the API).</li>
     * </ul>
     * Default: the project's groupId, then the provider library's name: com.example.devreg.
     */
    @Parameter
    private String basePackage;

    /**
     * The Java module of the API, in the module-info.java the goal writes: it exports {@code .api}, {@code .types} and
     * {@code .runtime}, so the internal and jextract packages are visible to the generated classes and hidden from
     * the code that uses the API (when that code reads the API as a module, from the module path). Default:
     * {@code basePackage}.
     */
    @Parameter
    private String moduleName;

    /** Writes module-info.java (see {@code moduleName}). false: no module (to write your own, or none). */
    @Parameter(defaultValue = "true")
    private boolean generateModuleInfo;

    /**
     * Puts the native libraries into the jar: the provider library with the libraries it needs from its folder, and
     * the safe wrapper library, in {@code <basePackage>/native/linux-<arch>/} with a {@code libraries.txt} that gives
     * their load order (each after the ones it needs, the safe wrapper's last). At run time the API copies them into a private temporary folder and loads them from there. With
     * false, the API loads them from the folders they are in now ({@code providerLibraryDir},
     * {@code safeWrapperLibraryDir}). Either way, {@code libraryDirVariable} can name another folder at run time.
     */
    @Parameter(defaultValue = "true")
    private boolean bundleNativeLibraries;

    /**
     * Whether the native libraries load by themselves, on the first call into the API (the default). false: the
     * application loads them, with {@code NativeLibraries.load()} or {@code NativeLibraries.load(folder)} (in
     * {@code <basePackage>.runtime}), and a call into the API before that is an IllegalStateException. Either way, an
     * application can choose at run time: {@code -D<basePackage>.autoLoadNativeLibraries=true|false}.
     */
    @Parameter(property = "native-to-ffm.autoLoadNativeLibraries", defaultValue = "true")
    private boolean autoLoadNativeLibraries;

    /**
     * Additional files to put into the jar with the native libraries: configuration files, licences, data the provider
     * library reads. Each is a file or a folder (relative to the project); a folder brings everything in it, named
     * {@code folder/path-in-it}. At run time they are on disk next to the libraries, where the provider library can
     * find them, and Java gets their path with {@code AdditionalFiles.path(name)}. With {@code bundleNativeLibraries}
     * false, they stay where they are. An entry may also be a comma-separated list, so the files can come from one
     * property: {@code <additionalFiles>${my.files}</additionalFiles>}, with {@code -Dmy.files=a.cfg,data/}.
     * Default: none.
     */
    @Parameter
    private List<String> additionalFiles = new ArrayList<>();

    /**
     * The environment variable (or system property) that, when set at run time, names the folder the API loads the
     * native libraries from, instead of the jar or the folders they were generated in. Default:
     * &lt;PROVIDERLIBRARY&gt;_LIBRARY_DIR (FRUITSTORE_LIBRARY_DIR for fruitstore).
     */
    @Parameter
    private String libraryDirVariable;

    /**
     * The environment variable (or system property) that, when set at run time, names a folder to copy the
     * {@code additionalFiles} into before the native libraries are loaded: for a provider library that opens them by
     * a relative path, {@code .} (the working directory). Default: &lt;PROVIDERLIBRARY&gt;_FILES_DIR
     * (FRUITSTORE_FILES_DIR for fruitstore). In code: {@code AdditionalFiles.copyTo(dir)}.
     */
    @Parameter
    private String filesDirVariable;

    /** The Java API (a source folder of the project). */
    @Parameter(defaultValue = "${project.build.directory}/generated-sources/ffm-api")
    private File apiOutputDirectory;

    /** jextract's output (a source folder of the project). */
    @Parameter(defaultValue = "${project.build.directory}/generated-sources/jextract")
    private File jextractOutputDirectory;

    // ==== Optional: the safe wrapper (an intermediate step: a C function for every provider function, that
    // ==== catches what it throws)

    /**
     * Base name of the safe wrapper's files (&lt;name&gt;_safe.h, &lt;name&gt;_safe.cpp, &lt;name&gt;_model.json)
     * and of jextract's class (&lt;name&gt;_safe_h). Default: the provider library's name.
     */
    @Parameter
    private String safeWrapperName;

    /** Prefix of the wrapper functions: safe_updateRegistry wraps updateRegistry. */
    @Parameter(defaultValue = "safe_")
    private String safeWrapperPrefix;

    /** The safe wrapper library's name. Default: {@code providerLibrary} + "_safe" (libdevreg_safe.so). */
    @Parameter
    private String safeWrapperLibrary;

    /**
     * The safe wrapper's header, source and model, with the C views of the provider headers: to read when
     * investigating, or to keep in version control (set it to a folder of the project, and a change in the provider
     * headers shows up as a diff).
     */
    @Parameter(defaultValue = "${project.build.directory}/safe-wrapper")
    private File safeWrapperDirectory;

    /** The safe wrapper library. Default: {@code safeWrapperDirectory}/lib. */
    @Parameter
    private File safeWrapperLibraryDir;

    /**
     * Macros the provider's headers need, each {@code NAME} or {@code NAME=value} (VENDOR_LINUX, API_LEVEL=3): given to
     * the C++ compiler that builds the safe wrapper and to jextract, so both read the headers the same way. Default:
     * none.
     */
    @Parameter
    private List<String> providerDefines = new ArrayList<>();

    /**
     * More options for the C++ compiler that builds the safe wrapper, after the defaults ({@code -std=c++17 -O2}):
     * {@code -std=c++20}, {@code -D_GLIBCXX_USE_CXX11_ABI=0} (a provider built with the old libstdc++ ABI),
     * {@code -static-libstdc++}. Default: none.
     */
    @Parameter
    private List<String> safeWrapperCompilerOptions = new ArrayList<>();

    /**
     * The C++ compiler that builds the safe wrapper: the family the provider library was built with (GCC or Clang).
     * Default: $CXX, else c++.
     */
    @Parameter(property = "native-to-ffm.compiler")
    private String safeWrapperCompiler;

    // ==== Optional: tools

    /** jextract (https://jdk.java.net/jextract): on the PATH, or its path (/opt/jextract-25/bin/jextract). */
    @Parameter(property = "jextract.executable", defaultValue = "jextract")
    private String jextractExecutable;

    /**
     * Regenerates even when nothing it is generated from has changed. By default the goal skips the generation when
     * the headers, the libraries, the additional files, the configuration, the plugin, the JDK and jextract are the
     * same as for the last generation, and its output is as it left it.
     */
    @Parameter(property = "native-to-ffm.force", defaultValue = "false")
    private boolean force;

    /** Skips the generation (and adds no source folders). */
    @Parameter(property = "native-to-ffm.skip", defaultValue = "false")
    private boolean skip;

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    /** A native library to bundle and load: the name the dynamic linker knows it by, and its file now. */
    private record Native(String name, Path file) {
    }

    /**
     * The configuration with every default filled in. {@code natives}: in load order, the provider library's
     * dependencies, the provider library, and the safe wrapper library last (built in step 2).
     */
    private record Settings(List<Path> includeDirs, Path libraryDir, List<Path> searchDirs, String library,
                            Path libraryFile, List<Native> natives, String basePackage, String moduleName, String name,
                            String wrapperLibrary, Path wrapperLibraryDir, String libraryDirVariable,
                            String filesDirVariable) {
        List<String> libraryNames() {
            return natives.stream().map(Native::name).toList();
        }
    }

    /** Maven's log, kept for target/native-to-ffm-build.log. */
    private BuildLog buildLog;

    @Override
    public Log getLog() {
        if (buildLog == null) buildLog = new BuildLog(super.getLog());
        return buildLog;
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("skipped (native-to-ffm.skip)");
            return;
        }
        if (!"Linux".equals(System.getProperty("os.name"))) {
            throw new MojoFailureException("native-to-ffm-bindings-generator runs on Linux only, not on "
                    + System.getProperty("os.name"));
        }
        // every run's log, with the build machine's details, in one file: what to look at (or send) when it fails
        Path report = Path.of(project.getBuild().getDirectory(), "native-to-ffm-build.log");
        String shown = project.getBasedir() == null ? report.toString()
                : project.getBasedir().toPath().toAbsolutePath().relativize(report.toAbsolutePath()).toString();
        BuildLog log = (BuildLog) getLog();
        try {
            logMachine();
            run();
            log.write(report, "[INFO] native-to-ffm: done");
        } catch (MojoFailureException e) {
            log.write(report, "[ERROR] native-to-ffm: FAILED: " + e.getMessage());
            throw new MojoFailureException(e.getMessage() + seeLog(shown), e.getCause());
        } catch (MojoExecutionException e) {
            log.error("native-to-ffm: FAILED, unexpectedly", e.getCause() != null ? e.getCause() : e);
            log.write(report, "[ERROR] native-to-ffm: FAILED: " + e.getMessage());
            throw new MojoExecutionException(e.getMessage() + seeLog(shown), e.getCause());
        }
    }

    private static String seeLog(String file) {
        return " [the goal's log, with the build machine's details: " + file + "]";
    }

    private void run() throws MojoExecutionException, MojoFailureException {
        Path jextractOut = Path.of(path(jextractOutputDirectory)), apiOut = Path.of(path(apiOutputDirectory));
        try {
            Settings s = settings();
            Map<String, Path> files = additionalFiles(s.libraryNames());
            Fingerprint.State state = new Fingerprint.State(stampFile(apiOut), inputs(s, files, apiOut, jextractOut),
                    outputDirs(s, apiOut, jextractOut));
            if (!force && state.upToDate()) {
                getLog().info("up to date: the headers, libraries, additional files and configuration are as they were"
                        + " for the last generation (-Dnative-to-ffm.force=true regenerates)");
                logSystemFloor(s);
                if (bundleNativeLibraries) addResources();
            } else {
                state.forget();
                generate(s, files, apiOut, jextractOut);
                state.record();
            }
        } catch (Fail | GenException e) {
            throw new MojoFailureException(e.getMessage(), e);
        } catch (MojoFailureException e) {
            throw e;
        } catch (Exception e) {
            throw new MojoExecutionException(e.getMessage(), e);
        }
        project.addCompileSourceRoot(jextractOut.toString());
        project.addCompileSourceRoot(apiOut.toString());
    }

    // ------------------------------------------------------------------------ the build machine, for the log

    private static final long LOW_SPACE = 100L * 1024 * 1024;

    /**
     * Logs what a failure on another machine needs to be understood: the system, the JDK, and the free space where
     * the compiler, jextract and this JVM write temporary files, and where the build writes (a warning when low).
     */
    private void logMachine() {
        Log log = getLog();
        log.info("build machine: " + System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch") + ", JDK " + System.getProperty("java.version") + " ("
                + System.getProperty("java.home") + "), " + Runtime.getRuntime().availableProcessors() + " CPUs, "
                + human(Runtime.getRuntime().maxMemory()) + " heap");
        String tmpdir = System.getenv("TMPDIR");
        String compilerTmp = tmpdir != null && !tmpdir.isBlank() && Files.isDirectory(Path.of(tmpdir)) ? tmpdir : "/tmp";
        if (tmpdir != null && !tmpdir.isBlank() && !Files.isDirectory(Path.of(tmpdir))) {
            log.warn("TMPDIR=" + tmpdir + " is not a folder: the C++ compiler writes its temporary files to /tmp instead");
        }
        String jextractTmp = javaTmpdir(System.getenv("JDK_JAVA_OPTIONS"), javaTmpdir(System.getenv("JAVA_TOOL_OPTIONS"), "/tmp"));
        Map<String, List<String>> uses = new LinkedHashMap<>();
        uses.computeIfAbsent(compilerTmp, k -> new ArrayList<>()).add("the C++ compiler's temporary files"
                + (compilerTmp.equals(tmpdir) ? " (from TMPDIR)" : ""));
        uses.computeIfAbsent(jextractTmp, k -> new ArrayList<>()).add("jextract's temporary files");
        uses.computeIfAbsent(System.getProperty("java.io.tmpdir"), k -> new ArrayList<>())
                .add("this JVM's java.io.tmpdir");
        uses.computeIfAbsent(project.getBuild().getDirectory(), k -> new ArrayList<>()).add("the build's output");
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, List<String>> u : uses.entrySet()) {
            Path dir = Path.of(u.getKey());
            Long free = usableSpace(dir);
            parts.add(u.getKey() + ": " + (free == null ? "unknown" : human(free)) + " free, for " + String.join(", ", u.getValue()));
            if (free != null && free < LOW_SPACE) {
                log.warn("only " + human(free) + " free in " + dir + " (" + String.join(", ", u.getValue()) + "): the"
                        + " build may fail with \"No space left on device\". Free space there, or move the temporary"
                        + " files: TMPDIR=/path/with/space JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/path/with/space mvn ...");
            }
        }
        log.info("free space: " + String.join("; ", parts));
    }

    /** The java.io.tmpdir a JVM started with these options gets ({@code otherwise} if they do not set it). */
    static String javaTmpdir(String options, String otherwise) {
        if (options == null) return otherwise;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("-Djava\\.io\\.tmpdir=(\\S+)").matcher(options);
        String found = otherwise;
        while (m.find()) found = m.group(1);
        return found;
    }

    /** The free space of the file system of dir, or of its closest existing parent; null if unknown. */
    private static Long usableSpace(Path dir) {
        for (Path d = dir.toAbsolutePath(); d != null; d = d.getParent()) {
            try {
                if (Files.exists(d)) return Files.getFileStore(d).getUsableSpace();
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    static String human(long bytes) {
        String[] units = {"bytes", "KB", "MB", "GB", "TB"};
        double v = bytes;
        int u = 0;
        while (v >= 1024 && u < units.length - 1) {
            v /= 1024;
            u++;
        }
        return u == 0 ? bytes + " bytes" : (v < 10 ? String.format(Locale.ROOT, "%.1f", v) : String.valueOf(Math.round(v))) + " " + units[u];
    }

    /** The tools a generation runs, and their versions. */
    private void logTools() {
        String cxx = compiler() != null ? compiler() : "c++";
        getLog().info("tools: C++ compiler " + onPath(cxx) + " (" + version(cxx, "--version") + "), jextract "
                + onPath(jextractExecutable) + " (" + version(jextractExecutable, "--version") + ")");
    }

    /** The real file a command runs (another c++ first on the PATH is another compiler), or the command itself. */
    private static String onPath(String command) {
        try {
            Path found = null;
            if (command.contains("/")) {
                found = Path.of(command);
            } else {
                for (String d : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
                    if (!d.isBlank() && Files.isExecutable(Path.of(d, command))) {
                        found = Path.of(d, command);
                        break;
                    }
                }
            }
            return found != null && Files.exists(found) ? found.toRealPath().toString() : command + ", not found";
        } catch (IOException | RuntimeException e) {
            return command;
        }
    }

    /** The first line of what {@code command option} prints, or why there is none. */
    private static String version(String command, String option) {
        try {
            Process p = new ProcessBuilder(command, option).redirectErrorStream(true).start();
            p.getOutputStream().close();
            java.util.concurrent.CompletableFuture<String> out = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(p.getInputStream().readAllBytes());
                } catch (IOException e) {
                    return "";
                }
            });
            if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "version unknown: " + option + " did not answer in 30 s";
            }
            String first = out.get(5, java.util.concurrent.TimeUnit.SECONDS).lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("Picked up ")).findFirst().orElse("");
            return p.exitValue() == 0 && !first.isEmpty() ? first.strip() : "version unknown: " + option + " failed";
        } catch (IOException | InterruptedException | java.util.concurrent.ExecutionException
                 | java.util.concurrent.TimeoutException | RuntimeException e) {
            return "version unknown: " + e.getMessage();
        }
    }

    /** The five steps: CppToC, BuildSafeLib, bundling, jextract, RecordGen. */
    private void generate(Settings s, Map<String, Path> files, Path apiOut, Path jextractOut) throws Exception {
        Log log = getLog();
        logTools();
        String ffmPackage = s.basePackage() + ".ffi";
        String includes = String.join(",", s.includeDirs().stream().map(Path::toString).toList());

        // 1. provider headers -> C views, safe wrapper source, model
        CppToC.Result c = CppToC.run(args(
                "--include-dir", includes,
                "--headers=" + String.join(",", providerHeaders),
                "--exclude=" + String.join(",", providerHeaderExcludes),
                "--out", path(safeWrapperDirectory),
                "--name", s.name(),
                "--safe-prefix", safeWrapperPrefix,
                "--array-params=" + String.join(",", providerArrayParameters),
                "--exceptions=" + String.join(",", providerExceptions),
                "--exception-headers=" + String.join(",", providerExceptionHeaders)), log::info, log::warn);

        // 2. safe wrapper -> its library, linked to the provider library (skipped when up to date); the layout
        //    probe -> the C++ compiler's struct layouts, which RecordGen compares with jextract's
        BuildSafeLib.run(concat(args(
                "--source", c.safeSource().toString(),
                "--layouts", c.layoutsSource().toString(),
                "--include", includes,
                "--provider-lib-dir", s.libraryFile().getParent().toString(),
                "--provider-lib", s.library(),
                "--provider-lib-file", s.libraryFile().getFileName().toString(),
                "--rpath-link", String.join(",", s.searchDirs().stream().map(Path::toString).toList()),
                "--out", s.wrapperLibraryDir().toString(),
                "--name", s.wrapperLibrary(),
                "--force", String.valueOf(force)), compilerOptions(), args(
                compiler() != null ? "--cxx" : null, compiler())), log::info, log::warn);
        Path layouts = BuildSafeLib.layoutsFile(s.wrapperLibraryDir(), c.layoutsSource());

        // 3. the native libraries -> the jar's resources (or not: the API loads them from their folders)
        String apiId = Fingerprint.ofApi(c.includeDir());
        bundle(s, files, logSystemFloor(s), apiId);

        // 4. safe wrapper header -> FFM bindings. No --library (and no --use-system-load-library): the API loads
        //    the libraries by their full path (NativeLibraryLoader), and RecordGen points the bindings' symbol
        //    lookup at the safe wrapper library alone (NativeLibraryLoader.SYMBOLS)
        deletePackage(apiOut, s.basePackage());
        deletePackage(jextractOut, ffmPackage);
        List<String> jextract = new ArrayList<>(List.of(jextractExecutable, "--output", jextractOut.toString(),
                "--target-package", ffmPackage, "-I", c.includeDir().toString()));
        for (String d : providerDefines) if (!blank(d)) jextract.addAll(List.of("--define-macro", d.strip()));
        jextract.add(c.safeHeader().toString());
        runJextract(jextract);

        // 5. model + FFM bindings -> Java API
        RecordGen.run(args(
                "--model", c.model().toString(),
                "--jextract", jextractOut.toString(),
                "--jextract-package", ffmPackage,
                "--package", s.basePackage(),
                "--out", apiOut.toString(),
                "--libraries=" + String.join(",", s.libraryNames()),
                "--library-dir-variable=" + s.libraryDirVariable(),
                "--files-dir-variable=" + s.filesDirVariable(),
                bundleNativeLibraries ? null : "--library-paths=" + String.join(",",
                        s.natives().stream().map(n -> n.file().toString()).toList()),
                "--files=" + String.join(",", files.keySet()),
                bundleNativeLibraries ? null : "--file-paths=" + String.join(",",
                        files.values().stream().map(Path::toString).toList()),
                "--auto-load=" + autoLoadNativeLibraries,
                "--api-id=" + apiId,
                Files.isRegularFile(layouts) ? "--layouts=" + layouts : null,
                s.moduleName() != null ? "--module=" + s.moduleName() : null), log::info, log::warn);
    }

    /** --cxx-option for each of safeWrapperCompilerOptions, and -D for each of providerDefines. */
    private String[] compilerOptions() {
        List<String> a = new ArrayList<>();
        for (String d : providerDefines) if (!blank(d)) a.addAll(List.of("--cxx-option", "-D" + d.strip()));
        for (String o : safeWrapperCompilerOptions) if (!blank(o)) a.addAll(List.of("--cxx-option", o.strip()));
        return a.toArray(String[]::new);
    }

    private String compiler() {
        return safeWrapperCompiler == null || safeWrapperCompiler.isBlank() ? null : safeWrapperCompiler;
    }

    /**
     * The oldest system the libraries run on, from the symbol versions they need (DT_VERNEED): logged, and written
     * into libraries.txt.
     */
    private Map<String, List<String>> logSystemFloor(Settings s) throws IOException, MojoFailureException {
        List<ElfFile> elfs = new ArrayList<>();
        for (Native n : s.natives()) {
            if (Files.isRegularFile(n.file())) elfs.add(ElfFile.read(n.file()));
        }
        Map<String, List<String>> floor = LoadOrder.minimumSystem(elfs, new HashSet<>(s.libraryNames()));
        if (!floor.isEmpty()) {
            getLog().info("runs where the system has at least: " + LoadOrder.summarize(floor) + " (" + LoadOrder.describe(floor)
                    + "; set by the build machine's compiler and libraries: build on the oldest Linux the application"
                    + " runs on)");
        }
        return floor;
    }

    // ---- the up-to-date check

    /** Where the last generation's fingerprints are: one file per API output folder (per execution). */
    private Path stampFile(Path apiOut) {
        return Path.of(project.getBuild().getDirectory(), "native-to-ffm", "generate-"
                + Fingerprint.of(apiOut.toString()).substring(0, 12) + ".state");
    }

    /** Everything the output depends on: configuration, plugin, JDK, jextract, and the input files' contents. */
    private String inputs(Settings s, Map<String, Path> files, Path apiOut, Path jextractOut) throws IOException {
        Fingerprint f = new Fingerprint();
        f.add("plugin", Fingerprint.ofCode(GenerateMojo.class));
        f.add("java", Runtime.version().toString());
        f.add("jextract", Fingerprint.ofExecutable(jextractExecutable));
        String cxx = compiler() != null ? compiler() : System.getenv().getOrDefault("CXX", "c++");
        f.add("compiler", BuildSafeLib.resolve(cxx));
        f.add("settings", s.toString());
        f.add("parameters", String.join("|", List.of(String.valueOf(providerHeaders), String.valueOf(providerHeaderExcludes),
                String.valueOf(providerArrayParameters), String.valueOf(providerExceptions),
                String.valueOf(providerExceptionHeaders), String.valueOf(providerDefines),
                String.valueOf(safeWrapperCompilerOptions), safeWrapperPrefix, path(safeWrapperDirectory),
                String.valueOf(bundleNativeLibraries), String.valueOf(autoLoadNativeLibraries), apiOut.toString(),
                jextractOut.toString(), project.getBuild().getDirectory(), String.valueOf(files))));
        for (Path d : s.includeDirs()) f.addTree("include", d);
        for (Native n : s.natives().subList(0, s.natives().size() - 1)) f.addFile("library " + n.name(), n.file());
        for (Map.Entry<String, Path> e : files.entrySet()) f.addFile("file " + e.getKey(), e.getValue());
        return f.hex();
    }

    /** The folders the goal writes: the up-to-date check also makes sure they are as it left them. */
    private List<Path> outputDirs(Settings s, Path apiOut, Path jextractOut) {
        List<Path> dirs = new ArrayList<>(List.of(apiOut, jextractOut, Path.of(path(safeWrapperDirectory)),
                s.wrapperLibraryDir()));
        if (bundleNativeLibraries) dirs.add(resourcesRoot());
        return dirs;
    }

    /** Fills in the defaults, checks what was set, and logs the result: what the build uses, and where from. */
    private Settings settings() throws IOException, MojoFailureException {
        Path root = providerDir == null ? null : Path.of(path(providerDir));
        if (root != null && !Files.isDirectory(root)) throw new MojoFailureException("providerDir: no folder " + root);
        if (root == null && (providerIncludeDirs.isEmpty() || providerLibraryDir == null)) {
            throw new MojoFailureException("set providerDir: the provider's root folder, with the headers in include/ and"
                    + " the library in lib/ (or set both providerIncludeDirs and providerLibraryDir)");
        }

        List<Path> includeDirs = new ArrayList<>();
        for (File d : providerIncludeDirs) includeDirs.add(Path.of(path(d)));
        if (includeDirs.isEmpty()) includeDirs.add(Files.isDirectory(root.resolve("include")) ? root.resolve("include") : root);
        for (Path d : includeDirs) if (!Files.isDirectory(d)) throw new MojoFailureException("providerIncludeDirs: no folder " + d);

        Path libraryDir;
        if (providerLibraryDir != null) {
            libraryDir = Path.of(path(providerLibraryDir));
        } else {
            libraryDir = Stream.of(root.resolve("lib").resolve(platform()), root.resolve("lib"), root)
                    .filter(Files::isDirectory).findFirst().orElseThrow();
        }
        Path libraryFile = blank(providerLibrary) ? findLibrary(libraryDir) : namedLibrary(libraryDir, providerLibrary.strip());
        String library = libraryFile.getFileName().toString().replaceFirst("^lib(.*?)\\.so(\\..*)?$", "$1");

        // the provider library and what it needs from its folder, in load order; the safe wrapper library last
        List<Path> searchDirs = new ArrayList<>(List.of(libraryDir));
        for (File d : providerLibrarySearchDirs) {
            Path dir = Path.of(path(d));
            if (!Files.isDirectory(dir)) throw new MojoFailureException("providerLibrarySearchDirs: no folder " + dir);
            searchDirs.add(dir);
        }
        List<Path> roots = new ArrayList<>();
        for (String r : providerRuntimeLibraries) {
            Path f = libraryDir.resolve(fileName(r.strip()));
            if (!Files.isRegularFile(f)) throw new MojoFailureException("providerRuntimeLibraries: no " + f);
            roots.add(f);
        }
        roots.add(libraryFile);
        LoadOrder.Result order;
        try {
            order = LoadOrder.resolve(roots, searchDirs, ElfFile.jvmMachine());
        } catch (LoadOrder.Problem e) {
            throw new MojoFailureException(e.getMessage());
        }
        List<Native> natives = new ArrayList<>();
        for (LoadOrder.Library l : order.libraries()) natives.add(new Native(l.name(), l.file()));
        String wrapperLibrary = blank(safeWrapperLibrary) ? library + "_safe" : safeWrapperLibrary.strip();
        Path wrapperLibraryDir = Path.of(path(safeWrapperLibraryDir != null ? safeWrapperLibraryDir
                : new File(safeWrapperDirectory, "lib")));
        natives.add(new Native(fileName(wrapperLibrary), wrapperLibraryDir.resolve(fileName(wrapperLibrary))));

        String base = blank(basePackage) ? defaultPackage(project.getGroupId(), library) : basePackage.strip();
        String module = !generateModuleInfo ? null : blank(moduleName) ? base : moduleName.strip();
        String name = blank(safeWrapperName) ? library.replaceAll("[^A-Za-z0-9_]", "_") : safeWrapperName.strip();
        String variable = blank(libraryDirVariable) ? RecordGen.defaultLibraryDirVariable(library) : libraryDirVariable.strip();
        String filesVariable = blank(filesDirVariable) ? RecordGen.defaultFilesDirVariable(library) : filesDirVariable.strip();

        Log log = getLog();
        log.info("provider headers: " + includeDirs.stream().map(Path::toString).toList()
                + (providerHeaders.isEmpty() ? ", every header" + (providerHeaderExcludes.isEmpty() ? ""
                : " but " + providerHeaderExcludes) : ", " + providerHeaders));
        log.info("provider library: " + libraryFile + (blank(providerLibrary) ? " (the lib*.so in "
                + libraryDir.getFileName() + "/ that no other library there needs)" : ""));
        log.info("native libraries, in load order: " + String.join(", ", natives.stream().map(Native::name).toList())
                + (order.system().isEmpty() ? "" : "; from the system: " + String.join(", ", order.system().keySet())));
        for (String w : order.warnings()) log.warn(w);
        for (String w : jdkNameClashes(natives, Path.of(System.getProperty("java.home"), "lib"))) log.warn(w);
        log.info("Java API: " + base + ".api, .types, .runtime" + (blank(basePackage) ? " (basePackage default)" : "")
                + (module != null ? ", module " + module : ", no module-info.java")
                + (bundleNativeLibraries ? "; the libraries in the jar" : "; the libraries loaded from their folders")
                + (autoLoadNativeLibraries ? ", loaded on the first call" : ", loaded by NativeLibraries.load()")
                + ", " + variable + " to load them from another folder"
                + (additionalFiles.stream().anyMatch(e -> !blank(e)) ? "; " + filesVariable + " to copy the additional"
                + " files to a folder before (AdditionalFiles.copyTo in code)" : ""));
        log.info("safe wrapper: " + path(safeWrapperDirectory) + " (" + name + "_safe.h, " + name + "_safe.cpp), "
                + wrapperLibraryDir.resolve(fileName(wrapperLibrary)));
        return new Settings(includeDirs, libraryDir, List.copyOf(searchDirs), library, libraryFile, List.copyOf(natives),
                base, module, name, wrapperLibrary, wrapperLibraryDir, variable, filesVariable);
    }

    /** The provider library in dir: the lib*.so file no other library there needs (other than the runtime libraries). */
    private Path findLibrary(Path dir) throws IOException, MojoFailureException {
        Set<String> exclude = new HashSet<>(providerRuntimeLibraries.stream().map(r -> fileName(r.strip())).toList());
        List<Path> top = LoadOrder.topLibraries(dir, exclude);
        if (top.size() == 1) return top.getFirst();
        if (top.isEmpty()) {
            throw new MojoFailureException("no provider library (lib*.so) in " + dir + ": the library goes into"
                    + " providerDir/lib/" + platform() + "/ or providerDir/lib/ (or set providerLibraryDir)");
        }
        throw new MojoFailureException("several libraries in " + dir + " that no other library there needs ("
                + String.join(", ", top.stream().map(f -> f.getFileName().toString()).toList()) + "): set"
                + " providerLibrary to the one whose functions the headers declare (the others, if it loads them"
                + " itself, in providerRuntimeLibraries)");
    }

    /** providerLibrary foo: libfoo.so, or (an SDK that ships no unversioned link) its one libfoo.so.N file. */
    private static Path namedLibrary(Path dir, String name) throws IOException, MojoFailureException {
        Path plain = dir.resolve(fileName(name));
        if (Files.isRegularFile(plain)) return plain;
        List<Path> versioned;
        try (Stream<Path> list = Files.list(dir)) {
            versioned = list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().matches(java.util.regex.Pattern.quote("lib" + name + ".so.")
                            + "[0-9][0-9.]*"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString().length())).toList();
        }
        Set<Path> real = new HashSet<>();
        for (Path p : versioned) real.add(p.toRealPath());
        if (real.size() == 1) return versioned.getFirst();                     // its shortest name: the SONAME, usually
        throw new MojoFailureException("providerLibrary: no " + plain + (versioned.isEmpty() ? "" : " and several"
                + " versions of it: " + versioned.stream().map(p -> p.getFileName().toString()).toList()));
    }

    /** com.example + devreg -> com.example.devreg, each part made a Java identifier (a-z, 0-9, _). */
    /**
     * The bundled libraries named like one of the JDK's (libnet.so, libzip.so, ...): the JVM loads most of those
     * itself, and the dynamic linker then gives the JDK's to every library that needs one of that name.
     */
    static List<String> jdkNameClashes(List<Native> natives, Path jdkLib) {
        List<String> warnings = new ArrayList<>();
        for (Native n : natives) {
            Path jdk = jdkLib.resolve(n.name());
            if (Files.isRegularFile(jdk)) {
                warnings.add(n.name() + " has the name of a library of the JDK (" + jdk + "). When the JVM has"
                        + " loaded its own (it loads most of them by itself), the libraries that need " + n.name()
                        + " would get the JDK's, and the bindings refuse to load. Ask the provider for the library"
                        + " under another name (its file name and its SONAME)");
            }
        }
        return warnings;
    }

    static String defaultPackage(String groupId, String library) {
        List<String> parts = new ArrayList<>();
        for (String part : (groupId + "." + library).split("\\.")) {
            String p = part.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
            if (p.isEmpty()) continue;
            if (Character.isDigit(p.charAt(0))) p = "_" + p;
            if (SourceVersion.isKeyword(p)) p += "_";
            parts.add(p);
        }
        return String.join(".", parts);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** devreg -> libdevreg.so */
    private static String fileName(String library) {
        return "lib" + library + ".so";
    }

    /**
     * The additionalFiles: their names (relative, with /) and where they are. A folder brings what is in it, as
     * folder/path-in-it.
     */
    private Map<String, Path> additionalFiles(List<String> libraries) throws IOException, MojoFailureException {
        Set<String> libraryFiles = new HashSet<>(libraries);
        Map<String, Path> files = new LinkedHashMap<>();
        List<String> entries = new ArrayList<>();
        for (String entry : additionalFiles) {
            if (entry != null) entries.addAll(List.of(entry.split(",")));
        }
        for (String entry : entries) {
            if (entry.isBlank()) continue;
            Path p = Path.of(entry.strip());
            p = (p.isAbsolute() ? p : project.getBasedir().toPath().resolve(p)).normalize();
            List<Path> found;
            if (Files.isRegularFile(p)) {
                found = List.of(p);
            } else if (Files.isDirectory(p)) {
                try (Stream<Path> walk = Files.walk(p)) {
                    found = walk.filter(Files::isRegularFile).sorted().toList();
                }
            } else {
                throw new MojoFailureException("additionalFiles: no " + p);
            }
            for (Path f : found) {
                String name = f.equals(p) ? p.getFileName().toString()
                        : p.getFileName() + "/" + p.relativize(f);
                if (libraryFiles.contains(name)) throw new MojoFailureException("additionalFiles: " + name + " is a library's name");
                if (files.put(name, f) != null) throw new MojoFailureException("additionalFiles: two files named " + name);
            }
        }
        return files;
    }

    /**
     * Copies the libraries into target/generated-resources/native-to-ffm/&lt;basePackage&gt;/native/linux-&lt;arch&gt;/,
     * with libraries.txt (their load order), the additional files into .../native/files/, and adds that folder to the
     * project's resources.
     */
    private void bundle(Settings s, Map<String, Path> additional, Map<String, List<String>> floor, String apiId)
            throws IOException, MojoFailureException {
        Path root = resourcesRoot();
        Path natives = root.resolve(s.basePackage().replace('.', '/')).resolve("native");
        Path dir = natives.resolve(platform()), filesDir = natives.resolve("files");
        deleteTree(dir);
        deleteTree(filesDir);
        if (!bundleNativeLibraries) return;
        Files.createDirectories(dir);
        for (Native n : s.natives()) {
            // under the name the dynamic linker knows it by (its SONAME): a symbolic link is copied as its target
            if (!Files.isRegularFile(n.file())) throw new MojoFailureException("bundleNativeLibraries: no " + n.file());
            Files.copy(n.file(), dir.resolve(n.name()));
        }
        StringBuilder index = new StringBuilder("# load order: each library after the ones it needs\n");
        index.append("# api ").append(apiId).append('\n');             // the API classes check it (merged jars)
        floor.forEach((file, versions) -> index.append("# needs from the system: ").append(file).append(' ')
                .append(String.join(", ", versions)).append(" or newer\n"));
        index.append(String.join("\n", s.libraryNames())).append('\n');
        Files.writeString(dir.resolve("libraries.txt"), index);
        for (Map.Entry<String, Path> f : additional.entrySet()) {
            Path to = filesDir.resolve(f.getKey());
            Files.createDirectories(to.getParent());
            Files.copy(f.getValue(), to);
        }
        addResources();
        getLog().info("bundled into the jar: " + root.relativize(dir) + "/" + s.libraryNames() + (additional.isEmpty()
                ? "" : ", and in " + root.relativize(filesDir) + "/: " + additional.keySet()));
    }

    private Path resourcesRoot() {
        return Path.of(project.getBuild().getDirectory(), "generated-resources", "native-to-ffm");
    }

    /** target/generated-resources/native-to-ffm/ -> the project's resources: the jar gets the libraries. */
    private void addResources() {
        Resource resource = new Resource();
        resource.setDirectory(resourcesRoot().toString());
        project.addResource(resource);
    }

    /**
     * linux-x86_64 (linux-aarch64, ...): this machine's folder, in providerDir/lib/ and in the jar. The same as
     * NativeLibraryLoader.platform() in the generated code, which looks for it at run time.
     */
    static String platform() {
        String arch = System.getProperty("os.arch");
        return "linux-" + switch (arch) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            default -> arch.replaceAll("[^a-z0-9_]", "");
        };
    }

    /** An absolute path without "..": Maven gives ${project.basedir}/../provider as it is. */
    private static String path(File f) {
        return f.toPath().toAbsolutePath().normalize().toString();
    }

    /** The arguments, without the nulls (an option left out). */
    private static String[] args(String... args) {
        return Stream.of(args).filter(a -> a != null).toArray(String[]::new);
    }

    private static String[] concat(String[]... parts) {
        return Stream.of(parts).flatMap(Stream::of).toArray(String[]::new);
    }

    /** Runs jextract; its output goes to the log. */
    private void runJextract(List<String> command) throws IOException, InterruptedException, MojoFailureException {
        getLog().info(String.join(" ", command));
        Process p;
        try {
            p = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new MojoFailureException("cannot run jextract '" + jextractExecutable + "' (" + e.getMessage() + "): put its"
                    + " bin folder on the PATH, or pass -Djextract.executable=/opt/jextract-25/bin/jextract");
        }
        List<String> output = new ArrayList<>();
        try (BufferedReader out = p.inputReader()) {
            out.lines().forEach(line -> {
                output.add(line);
                if (line.startsWith("Picked up ")) return;   // the JVM's JAVA_TOOL_OPTIONS echo: noise (and proxy settings)
                // jextract's warnings ("<file>:<line>:<col>: warning: Skipping ...") are the build's warnings
                if (line.startsWith("WARNING") || line.contains(": warning:")) getLog().warn("jextract: " + line);
                else if (line.contains(": error:")) getLog().error("jextract: " + line);
                else getLog().info(line);
            });
        }
        int exit = p.waitFor();
        if (exit != 0) throw new MojoFailureException(jextractFailure(output, exit));
    }

    private static final java.util.regex.Pattern TEMP_FILE = java.util.regex.Pattern.compile("(/\\S*jextract\\$\\d+\\.pch)");

    /**
     * Why jextract failed: the machine (it could not write its temporary file, in its JVM's java.io.tmpdir, /tmp by
     * default: full, missing or not writable; no space), or its own messages.
     */
    static String jextractFailure(List<String> output, int exit) {
        String moveTmp = "JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/path/with/space mvn ...";
        for (String line : output) {
            java.util.regex.Matcher m = TEMP_FILE.matcher(line);
            if (m.find()) {
                Path file = Path.of(m.group(1));
                String folder = file.getParent() == null ? "/" : file.getParent().toString();
                String why = line.contains("NoSuchFileException") ? "does not exist"
                        : line.contains("AccessDeniedException") ? "is not writable" : "is full or not writable";
                return "jextract could not write its temporary file " + file + ": " + folder + " " + why + ". This is"
                        + " the machine, not the code: " + (why.equals("does not exist") ? "create " + folder
                        : why.equals("is not writable") ? "make " + folder + " writable" : "free space in " + folder)
                        + ", or give jextract's JVM another temporary folder (" + moveTmp + "), then build again";
            }
            if (line.contains("No space left on device") || line.contains("Disk quota exceeded")) {
                return "jextract ran out of disk space (" + line.strip() + "). This is the machine, not the code: free"
                        + " space in the build's folder and in java.io.tmpdir (/tmp by default; " + moveTmp + " moves"
                        + " it), then build again";
            }
        }
        return "jextract failed (exit code " + exit + "): its messages are above";
    }

    /** A generated package is written from scratch: what the headers no longer have must not stay behind. */
    private void deletePackage(Path root, String pkg) throws IOException {
        Path dir = root.resolve(pkg.replace('.', '/'));
        if (!Files.isDirectory(dir)) return;
        List<Path> kept = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path f : walk.sorted(Comparator.reverseOrder()).toList()) {     // files before their folders
                if (Files.isDirectory(f)) {
                    try (Stream<Path> in = Files.list(f)) {
                        if (in.findAny().isEmpty()) Files.delete(f);
                    }
                } else if (RecordGen.generated(f)) {
                    Files.delete(f);
                } else {
                    kept.add(f);
                }
            }
        }
        if (!kept.isEmpty()) {
            getLog().warn("kept " + kept.size() + " file(s) the generator did not write, in a folder it generates into ("
                    + dir + "): " + kept.stream().limit(5).map(f -> dir.relativize(f).toString()).toList()
                    + (kept.size() > 5 ? ", ..." : "") + ". Generated output is best kept in its own folder");
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
        }
    }
}
