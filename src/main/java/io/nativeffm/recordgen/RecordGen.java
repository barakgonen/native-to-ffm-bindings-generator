package io.nativeffm.recordgen;

import io.nativeffm.recordgen.Api.ApiFunction;
import io.nativeffm.recordgen.Api.Facade;
import io.nativeffm.recordgen.Types.EnumInfo;
import io.nativeffm.recordgen.Types.StructInfo;

import java.io.IOException;
import java.lang.foreign.GroupLayout;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.PaddingLayout;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * RecordGen: the Java side of the bindings pipeline. It reads the model CppToC wrote and jextract's output for the
 * safe wrapper header, and writes into --out, under --package &lt;base&gt;:
 * <pre>
 *   &lt;base&gt;.api        one API class per header (or per Java class several headers share): its #define
 *                     constants, and a static method per function, calling the safe wrapper (ApiWriter)
 *   &lt;base&gt;.types      one value class per struct: getters, setters, a builder, read from / written to native memory
 *                     (RecordWriter); one Java enum per C enum (EnumWriter)
 *   &lt;base&gt;.runtime    what the API is used with: NativeArray, Ref, NativeRecord, NativeEnum, SafeWrapper and the
 *                     error types, AdditionalFiles (template/runtime/, copied with the package replaced)
 *   &lt;base&gt;.internal   what the generated classes share: RecordSupport, SafeCalls (filled in with the layout
 *                     checks), NativeLibraryLoader (filled in with the libraries and files) (template/internal/)
 * </pre>
 * jextract's bindings are in --jextract-package, &lt;base&gt;.ffi for the Maven goal. With --module,
 * --out/module-info.java: a module that exports api, types and runtime, so internal and the jextract package are
 * visible to the generated classes and to nothing outside the module.
 * From jextract it takes only what C compilers know and the model does not: struct layouts (offsets, sizes,
 * array dimensions) and the downcall methods. It compiles the jextract output in a temporary directory and reads
 * it by reflection.
 * <pre>
 * usage: java io.nativeffm.recordgen.RecordGen --model &lt;name&gt;_model.json
 *            --jextract &lt;jextract --output dir&gt; --jextract-package &lt;pkg&gt; --package &lt;pkg&gt; --out &lt;dir&gt;
 *            [--libraries &lt;file&gt;,...] [--library-dir-variable &lt;NAME&gt;] [--library-paths &lt;path&gt;,...]
 *            [--files &lt;name&gt;,...] [--file-paths &lt;path&gt;,...] [--files-dir-variable &lt;NAME&gt;]
 *            [--auto-load true|false] [--module &lt;module name&gt;]
 *            [--layouts &lt;name&gt;_layouts.txt] [--api-id &lt;id&gt;]
 * </pre>
 * For NativeLibraryLoader, which loads them by their full path: --libraries, the native libraries' file names in
 * load order, each after the ones it needs (libdevcore.so.1,libdevreg.so,libdevreg_safe.so: the provider library's
 * dependencies, the provider library, the safe wrapper library); --library-dir-variable, the environment variable
 * that can name their folder (default: &lt;PROVIDER&gt;_LIBRARY_DIR, from the next to last library);
 * --library-paths, one per library, where it is when the libraries are not in the jar; --files, the additional
 * files' names (next to the libraries), and --file-paths, one per file, where they are when they are not in the
 * jar; --files-dir-variable, the environment variable that can name a folder to copy them into before the
 * libraries are loaded (default: &lt;PROVIDER&gt;_FILES_DIR); --auto-load false, the API does not load the libraries on its first call (the application calls
 * NativeLibraries.load(); -D&lt;package&gt;.autoLoadNativeLibraries overrides it at run time); --layouts, the
 * C++ compiler's struct layouts (BuildSafeLib --layouts): RecordGen compares them with jextract's and stops on a
 * difference, so a C view that does not describe the C++ struct fails the build, not a call at run time;
 * --api-id, what the API was generated from (the Maven goal: a hash of the C views, also in libraries.txt), for
 * NativeLibraryLoader's check that the jar's libraries come from the same generation.
 */
public final class RecordGen {

    /** The classes copied as they are into &lt;base&gt;.runtime and &lt;base&gt;.internal (template/&lt;package&gt;/). */
    private static final List<String> RUNTIME = List.of("NativeRecord", "NativeEnum", "NativeHandle", "NativeCallback", "NativeArray", "Pointer", "Ref",
            "SafeWrapper", "SafeError", "SafeException", "SafeErrorHandler", "AdditionalFiles", "NativeLibraries");
    private static final List<String> INTERNAL = List.of("RecordSupport");

    /**
     * Names a struct or enum class cannot have, because the generated API classes import their package together
     * with these (they get a Struct or Enum suffix).
     */
    private static final Set<String> RESERVED = Set.of("NativeRecord", "NativeEnum", "NativeHandle", "NativeCallback", "Callbacks", "NativeArray", "Pointer", "Ref",
            "SafeWrapper", "SafeError", "SafeException", "SafeErrorHandler", "AdditionalFiles", "NativeLibraries", "RecordSupport",
            "SafeCalls", "NativeLibraryLoader", "Arena", "MemorySegment", "MemoryLayout", "SegmentAllocator", "ValueLayout",
            "AddressLayout", "GroupLayout", "StructLayout", "SequenceLayout", "Linker", "SymbolLookup",
            "FunctionDescriptor", "Objects", "Object", "String", "Integer", "Long", "Short", "Byte", "Double", "Float",
            "Boolean", "Character", "Math", "System", "List");

    private Path modelFile, jextract, out, layouts;
    private String apiId = "";
    private String jextractPkg, pkg, module;
    private List<String> libraries = List.of(), libraryPaths = List.of(), files = List.of(), filePaths = List.of();
    private String libraryDirVariable;
    private String filesDirVariable;
    private boolean autoLoad = true;

    static final String USAGE = "usage: java io.nativeffm.recordgen.RecordGen --model <file> --jextract <dir>"
            + " --jextract-package <pkg> --package <pkg> --out <dir> [--libraries <file>,...]"
            + " [--library-dir-variable <NAME>] [--library-paths <path>,...] [--files <name>,...] [--file-paths <path>,...]"
            + " [--files-dir-variable <NAME>]"
            + " [--auto-load true|false]"
            + " [--module <name>] [--layouts <name>_layouts.txt] [--api-id <id>]";

    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("-h") || Arrays.asList(args).contains("--help")) {
            System.out.println(USAGE);
            return;
        }
        try {
            run(args, System.out::println, w -> System.err.println("warning: " + w));
        } catch (GenException e) {
            System.err.println("RecordGen: " + e.getMessage());
            System.exit(1);
        }
    }

    /**
     * Runs RecordGen with the command line's options (the Maven plugin calls this too).
     *
     * @param info the summary
     * @param warn the warnings
     * @throws GenException for a wrong option, or a model and jextract output that do not match
     */
    public static void run(String[] args, Consumer<String> info, Consumer<String> warn) throws Exception {
        RecordGen g = new RecordGen();
        g.parseArgs(args);
        g.run(info, warn);
    }

    private void parseArgs(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            String v = a.contains("=") ? a.substring(a.indexOf('=') + 1) : null;   // --opt=value or --opt value
            String opt = v != null ? a.substring(0, a.indexOf('=')) : a;
            if (v == null) {
                if (++i >= args.length) throw new GenException("missing value for " + opt);
                v = args[i];
            }
            switch (opt) {
                case "--model" -> modelFile = Path.of(v);
                case "--jextract" -> jextract = Path.of(v);
                case "--jextract-package" -> jextractPkg = v;
                case "--package" -> pkg = v;
                case "--out" -> out = Path.of(v);
                case "--module" -> module = v.isBlank() ? null : v;
                case "--libraries" -> libraries = list(v);
                case "--library-dir-variable" -> libraryDirVariable = v.isBlank() ? null : v.strip();
                case "--files-dir-variable" -> filesDirVariable = v.isBlank() ? null : v.strip();
                case "--library-paths" -> libraryPaths = list(v);
                case "--files" -> files = list(v);
                case "--file-paths" -> filePaths = list(v);
                case "--layouts" -> layouts = Path.of(v);
                case "--api-id" -> apiId = v.strip();
                case "--auto-load" -> autoLoad = switch (v.strip()) {
                    case "true" -> true;
                    case "false" -> false;
                    default -> throw new GenException("--auto-load: true or false, not " + v);
                };
                default -> throw new GenException("unknown option " + opt + " (try --help)");
            }
        }
        if (modelFile == null || jextract == null || jextractPkg == null || pkg == null || out == null) {
            throw new GenException("--model, --jextract, --jextract-package, --package and --out are required (try --help)");
        }
        if (Set.of(pkg, pkg + ".api", pkg + ".types", pkg + ".runtime", pkg + ".internal").contains(jextractPkg)) {
            throw new GenException("--jextract-package " + jextractPkg + " is one of the packages RecordGen writes (" + pkg
                    + ".api, .types, .runtime, .internal): use " + pkg + ".ffi");
        }
        for (String file : libraries) {
            if (!file.matches("[A-Za-z0-9_.+-]+\\.so(\\.[A-Za-z0-9_.+-]+)?")) {
                throw new GenException("--libraries: " + file + " is not a library's file name (libdevreg.so, libdevcore.so.1)");
            }
        }
        if (libraryDirVariable == null && !libraries.isEmpty()) {
            libraryDirVariable = defaultLibraryDirVariable(libraryName(libraries.get(Math.max(0, libraries.size() - 2))));
        }
        if (libraryDirVariable != null && !libraryDirVariable.matches("[A-Za-z_][A-Za-z0-9_.]*")) {
            throw new GenException("--library-dir-variable: " + libraryDirVariable + " is not a variable name");
        }
        if (filesDirVariable == null && !libraries.isEmpty()) {
            filesDirVariable = defaultFilesDirVariable(libraryName(libraries.get(Math.max(0, libraries.size() - 2))));
        }
        if (filesDirVariable != null && !filesDirVariable.matches("[A-Za-z_][A-Za-z0-9_.]*")) {
            throw new GenException("--files-dir-variable: " + filesDirVariable + " is not a variable name");
        }
        if (!libraryPaths.isEmpty() && libraryPaths.size() != libraries.size()) {
            throw new GenException("--library-paths: one path per library in --libraries (" + libraries.size() + ")");
        }
        for (String file : files) {
            if (file.startsWith("/") || file.contains("\\") || file.contains(":") || Arrays.asList(file.split("/")).contains("..")) {
                throw new GenException("--files: " + file + " is not a relative name");
            }
        }
        if (!filePaths.isEmpty() && filePaths.size() != files.size()) {
            throw new GenException("--file-paths: one path per file in --files (" + files.size() + ")");
        }
        if (module != null && !module.matches("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)*")) {
            throw new GenException("--module: " + module + " is not a Java module name");
        }
    }

    private void run(Consumer<String> info, Consumer<String> warn) throws Exception {
        Model model = Model.read(modelFile);
        List<String> warnings = new ArrayList<>();
        Types types = new Types(warnings);
        model.enums().forEach(types::addEnum);
        Jextract jx = Jextract.load(jextract, jextractPkg, types, model, warnings);
        if (layouts != null) checkLayouts(model, types, info);
        types.nameStructs();
        for (StructInfo s : types.all) {
            if (s.parent == null && RESERVED.contains(s.recordName)) {
                warnings.add("struct " + s.recordName + ": named " + s.recordName + "Struct (" + s.recordName
                        + " is a class the generated API uses)");
                s.recordName += "Struct";
            }
        }
        for (EnumInfo e : types.enums.values()) {
            if (RESERVED.contains(e.javaName)) {
                warnings.add("enum " + e.javaName + ": named " + e.javaName + "Enum (" + e.javaName
                        + " is a class the generated API uses)");
                e.javaName += "Enum";
            }
        }
        // opaque types, and structs whose layout jextract's output does not give: typed handles
        for (Model.Opaque o : model.opaques()) types.addHandle(o.name(), o.reason());
        Set<String> excluded = new LinkedHashSet<>();
        for (Model.Struct s : model.structs()) {
            if (types.struct(s.name()) == null && !types.enums.containsKey(s.name())) {
                // under an #if the defines make false for jextract (as for the C++ compiler): not in this API
                if (s.cond() != null) excluded.add(s.name() + " (#if " + s.cond() + ")");
                else types.addHandle(s.name(), "its layout is not in jextract's output");
            }
        }
        if (!excluded.isEmpty()) {
            info.accept("RecordGen: not in Java, as their #if leaves them out with these defines: " + String.join(", ", excluded));
        }
        for (Types.HandleInfo h : types.handles.values()) {
            if (RESERVED.contains(h.javaName)) {
                warnings.add("opaque type " + h.javaName + ": named " + h.javaName + "Handle (" + h.javaName
                        + " is a class the generated API uses)");
                h.javaName += "Handle";
            }
        }
        for (int i = 0; i < types.all.size(); i++) types.resolve(types.all.get(i));   // may add nested structs
        List<Facade> facades = new Api(types, jx, model.safePrefix(), warnings).facades(model);

        // what to generate: the bridged headers' types, the structs the functions use, and what those contain
        List<StructInfo> roots = new ArrayList<>();
        Set<EnumInfo> enums = new LinkedHashSet<>();
        for (Model.Header h : model.headers()) {
            for (String t : h.types()) {
                StructInfo st = types.struct(t);
                if (st != null) roots.add(st);
                else if (types.enums.containsKey(t)) enums.add(types.enums.get(t));
                else if (types.handles.containsKey(t) && !model.opaques().stream().anyMatch(o -> o.name().equals(t))) {
                    warnings.add(h.file() + ": type " + t + " not found in the jextract output: Java gets it as a handle,"
                            + " not a value class");
                } else if (!types.handles.containsKey(t) && model.structs().stream()
                        .noneMatch(x -> x.name().equals(t) && x.cond() != null)) {
                    warnings.add(h.file() + ": type " + t + " not found in the jextract output");
                }
            }
        }
        for (Facade fa : facades) {
            for (ApiFunction fn : fa.functions()) {
                if (fn.retStruct() != null) roots.add(fn.retStruct());
                fn.params().stream().filter(p -> p.struct() != null).forEach(p -> roots.add(p.struct()));
            }
        }
        for (Types.CallbackInfo cb : types.allCallbacks) roots.addAll(cb.structs);   // what callbacks get
        Set<StructInfo> structs = Types.closure(roots);
        enums.addAll(Types.enumsOf(structs));
        for (Facade fa : facades) {
            for (ApiFunction fn : fa.functions()) {
                if (fn.retEnum() != null) enums.add(fn.retEnum());
                fn.params().stream().filter(p -> p.enumInfo() != null).forEach(p -> enums.add(p.enumInfo()));
            }
        }
        for (Types.CallbackInfo cb : types.allCallbacks) enums.addAll(cb.enums);

        Path base = out.resolve(pkg.replace('.', '/'));
        Path apiDir = base.resolve("api"), typesDir = base.resolve("types"), runtimeDir = base.resolve("runtime"),
                internalDir = base.resolve("internal");
        for (Path d : List.of(apiDir, typesDir, runtimeDir, internalDir)) Files.createDirectories(d);
        Set<String> usedNames = new HashSet<>();
        RecordWriter records = new RecordWriter(pkg + ".types", pkg);
        for (StructInfo s : structs) {
            if (!usedNames.add(s.recordName)) throw new GenException("two structs map to record name " + s.recordName);
            write(typesDir.resolve(s.recordName + ".java"), records.write(s));
        }
        EnumWriter enumWriter = new EnumWriter(pkg + ".types", pkg);
        for (EnumInfo e : enums) {
            if (!usedNames.add(e.javaName)) throw new GenException("enum name " + e.javaName + " clashes with a record");
            write(typesDir.resolve(e.javaName + ".java"), enumWriter.write(e));
        }
        HandleWriter handleWriter = new HandleWriter(pkg + ".types", pkg);
        for (Types.HandleInfo h : types.handles.values()) {
            if (!usedNames.add(h.javaName)) throw new GenException("opaque type " + h.javaName + " clashes with a type");
            write(typesDir.resolve(h.javaName + ".java"), handleWriter.write(h));
        }
        CallbackWriter callbackWriter = new CallbackWriter(pkg);
        for (Types.CallbackInfo cb : types.callbacks.values()) {       // typedef'd callbacks: shared, in .types
            if (RESERVED.contains(cb.javaName) || usedNames.contains(cb.javaName)) {
                warnings.add("callback type " + cb.javaName + ": named " + cb.javaName + "Callback (" + cb.javaName
                        + " is taken)");
                cb.javaName += "Callback";
                cb.helper = "of" + cb.javaName;
            }
            if (!usedNames.add(cb.javaName)) throw new GenException("callback type " + cb.javaName + " clashes with a type");
            write(typesDir.resolve(cb.javaName + ".java"), callbackWriter.writeType(cb));
        }
        for (String name : RUNTIME) write(runtimeDir.resolve(name + ".java"), template("runtime", name));
        for (String name : INTERNAL) write(internalDir.resolve(name + ".java"), template("internal", name));
        boolean anyTypes = !structs.isEmpty() || !enums.isEmpty() || !types.handles.isEmpty() || !types.callbacks.isEmpty();
        ApiWriter api = new ApiWriter(pkg + ".api", pkg, anyTypes, callbackWriter);
        List<Facade> written = new ArrayList<>();
        for (Facade fa : facades) {
            if (!usedNames.add(fa.name())) {                // point.h with struct Point: PointConstants
                String other = fa.name() + (fa.functions().isEmpty() ? "Constants" : "Api");
                if (!usedNames.add(other)) throw new GenException("API class name " + fa.name() + " clashes with a class");
                warnings.add("class " + fa.name() + " (" + String.join(", ", fa.headers()) + ") clashes with a type of"
                        + " that name: named " + other);
                fa = new Facade(other, fa.functions(), fa.constants(), fa.headers());
            }
            written.add(fa);
            for (ApiFunction fn : fa.functions()) {                    // callbacks declared in place: nested in it
                for (Api.ApiParam p : fn.params()) {
                    if (p.callback() != null && p.callback().owner != null) {
                        p.callback().owner = fa.name();
                        p.callback().helper = "of" + fa.name() + p.callback().javaName;
                    }
                }
            }
            write(apiDir.resolve(fa.name() + ".java"), api.write(fa));
        }
        if (!types.allCallbacks.isEmpty()) {
            write(internalDir.resolve("Callbacks.java"), callbackWriter.writeHelpers(types.allCallbacks, anyTypes));
        }
        write(internalDir.resolve("SafeCalls.java"), safeCalls(model, types, jx, structs));
        write(internalDir.resolve("NativeLibraryLoader.java"), template("internal", "NativeLibraryLoader")
                .replace("/*LIBRARIES*/", literals(libraries))
                .replace("/*API_ID*/\"\"", literal(apiId))
                .replace("/*VARIABLE*/\"\"", literal(libraryDirVariable == null ? "" : libraryDirVariable))
                .replace("/*FILES_VARIABLE*/\"\"", literal(filesDirVariable == null || files.isEmpty() ? "" : filesDirVariable))
                .replace("/*AUTO_LOAD*/true", String.valueOf(autoLoad))
                .replace("/*GENERATION_PATHS*/", literals(libraryPaths))
                .replace("/*FILES*/", literals(files))
                .replace("/*GENERATION_FILES*/", literals(filePaths)));
        bindSymbolLookup(warnings);
        Path moduleInfo = out.resolve("module-info.java");
        // exported: the packages that have classes (a provider with functions only has no .types: javac rejects
        // exporting an empty package)
        List<String> exported = new ArrayList<>();
        for (Path d : List.of(apiDir, typesDir, runtimeDir)) {
            try (Stream<Path> files = Files.list(d)) {
                if (files.anyMatch(f -> f.toString().endsWith(".java"))) exported.add(d.getFileName().toString());
            }
        }
        if (module != null) write(moduleInfo, moduleInfo(exported));
        else if (Files.isRegularFile(moduleInfo) && generated(moduleInfo)) Files.delete(moduleInfo);   // an earlier run's

        warnings.forEach(warn);
        info.accept("RecordGen: wrote " + structs.size() + " classes, " + enums.size() + " enums"
                + (types.handles.isEmpty() ? "" : ", " + plural(types.handles.size(), "handle"))
                + written.stream().map(fa -> ", " + fa.name() + " (" + plural(fa.functions().size(), "function")
                        + (fa.constants().isEmpty() ? "" : ", " + plural(fa.constants().size(), "constant")) + ")")
                        .reduce("", String::concat)
                + ", SafeWrapper, NativeLibraryLoader (" + (libraries.isEmpty() ? "no libraries" : String.join(", ", libraries)
                        + (libraryDirVariable != null ? "; " + libraryDirVariable : "")
                        + (libraryPaths.isEmpty() ? "" : "; from their folders, not the jar")
                        + (autoLoad ? "" : "; loaded by NativeLibraries.load()"))
                + (files.isEmpty() ? "" : ", " + plural(files.size(), "additional file")
                        + (filesDirVariable != null ? "; " + filesDirVariable : ""))
                + ") to " + base + "/{api,types,runtime,internal}"
                + (module != null ? "; module-info.java: module " + module + " exports " + pkg + "."
                        + String.join(", .", exported.subList(0, exported.size() - 1)) + (exported.size() > 1 ? " and ." : "")
                        + exported.getLast() : ""));
    }

    /**
     * Points jextract's bindings at the safe wrapper library this API loads ({@code NativeLibraryLoader.SYMBOLS}),
     * instead of {@code SymbolLookup.loaderLookup()}, which searches every library of the class loader: the safe
     * wrapper of another bindings jar exports the same names. Done after jextract's output was read.
     */
    private void bindSymbolLookup(List<String> warnings) throws IOException {
        Path dir = jextract.resolve(jextractPkg.replace('.', '/'));
        if (!Files.isDirectory(dir)) return;
        String symbols = pkg + ".internal.NativeLibraryLoader.SYMBOLS";
        int bound = 0;
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String text = Files.readString(f);
                if (text.contains("SymbolLookup.loaderLookup()")) {
                    Files.writeString(f, text.replace("SymbolLookup.loaderLookup()", symbols));
                    bound++;
                }
            }
        }
        if (bound == 0) {
            warnings.add("jextract's output has no SymbolLookup.loaderLookup() to bind to the safe wrapper library:"
                    + " a jextract version this RecordGen does not know?");
        }
    }

    /**
     * Writes a generated file. A file there that the generators did not write (hand-written code, in an output folder
     * that is also a source folder) is never overwritten: that is an error.
     */
    private static void write(Path file, String content) throws IOException {
        if (Files.isRegularFile(file) && !generated(file)) {
            throw new GenException(file + " exists and was not generated: RecordGen does not overwrite it (move it, or"
                    + " choose another output folder)");
        }
        Files.writeString(file, content);
    }

    /** Whether the generators wrote this file: its first line says so (RecordGen, jextract, the module-info). */
    public static boolean generated(Path file) throws IOException {
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) {
            head = in.readNBytes(200);
        }
        String start = new String(head, StandardCharsets.UTF_8);
        return start.startsWith("// Generated by RecordGen") || start.startsWith("// Generated by jextract")
                || start.contains("generated by native-to-ffm-bindings-generator. Do not edit.");
    }

    /** libfruitstore.so -> fruitstore, libdevcore.so.1 -> devcore */
    static String libraryName(String file) {
        return file.replaceFirst("^lib", "").replaceFirst("\\.so(\\..*)?$", "");
    }

    /** The environment variable that can name a folder to copy the additional files to: FRUITSTORE_FILES_DIR. */
    public static String defaultFilesDirVariable(String providerLibrary) {
        return providerLibrary.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_") + "_FILES_DIR";
    }

    /** The environment variable that can name the libraries' folder: FRUITSTORE_LIBRARY_DIR for fruitstore. */
    public static String defaultLibraryDirVariable(String providerLibrary) {
        return providerLibrary.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_") + "_LIBRARY_DIR";
    }

    private static List<String> list(String commaSeparated) {
        return Arrays.stream(commaSeparated.split(",")).map(String::strip).filter(n -> !n.isEmpty()).toList();
    }

    private static String literals(List<String> strings) {
        return String.join(", ", strings.stream().map(RecordGen::literal).toList());
    }

    /** A Java string literal. */
    private static String literal(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** The module: the API's packages are exported; internal and the jextract package are not. */
    private String moduleInfo(List<String> exported) {
        StringBuilder exports = new StringBuilder();
        for (String p : exported) exports.append("    exports ").append(pkg).append('.').append(p).append(";\n");
        return """
                /**
                 * The Java API of the provider library, generated by native-to-ffm-bindings-generator. Do not edit.
                 * <p>
                 * Exported: the API classes ({@code %2$s.api}), the types ({@code %2$s.types}, if the provider has any) and
                 * what they are used with ({@code %2$s.runtime}). Not exported: {@code %2$s.internal}, which the generated
                 * classes share, and jextract's bindings of the safe wrapper, {@code %3$s}. Code that uses the API cannot
                 * see them, so every call goes through the API classes.
                 */
                module %1$s {
                %4$s}
                """.formatted(module, pkg, jextractPkg, exports);
    }

    /**
     * Compares jextract's struct layouts (from the C views) with the C++ compiler's (--layouts: BuildSafeLib's run of
     * CppToC's &lt;name&gt;_layouts.cpp, one line per struct: "Name size=8 align=4 a=0 b=4"). A struct the C++
     * compiler aligns more strictly than jextract (alignas, aligned(N): jextract keeps the size and the offsets but
     * not the larger alignment) gets the larger alignment in its record's LAYOUT. Any other difference (a size, an
     * offset, a field that only one of them has) stops the generation: the C view does not describe the C++ struct.
     */
    private void checkLayouts(Model model, Types types, Consumer<String> info) throws IOException {
        if (!Files.isRegularFile(layouts)) throw new GenException("--layouts: no file " + layouts);
        Map<String, Map<String, Long>> cxx = new HashMap<>();
        for (String line : Files.readAllLines(layouts)) {
            String[] words = line.strip().split("\\s+");
            if (words.length < 3) continue;
            Map<String, Long> values = new LinkedHashMap<>();
            for (int i = 1; i < words.length; i++) {
                int eq = words[i].indexOf('=');
                if (eq <= 0) throw new GenException("--layouts: " + layouts + ": not a layout line: " + line);
                values.put(words[i].substring(0, eq), Long.parseLong(words[i].substring(eq + 1)));
            }
            cxx.put(words[0], values);
        }
        List<String> problems = new ArrayList<>();
        int checked = 0;
        Set<String> names = new LinkedHashSet<>(model.probes());
        names.addAll(cxx.keySet());                                         // structs with #if inside: no offsets
        for (String name : names) {
            StructInfo st = types.struct(name);
            if (st == null || st.layout == null) continue;
            Map<String, Long> c = cxx.get(name);
            if (c == null) {
                String cond = model.structs().stream().filter(x -> x.name().equals(name) && x.cond() != null)
                        .map(Model.Struct::cond).findFirst().orElse(null);
                problems.add("struct " + name + ": jextract has it, the C++ compiler does not (no line in "
                        + layouts.getFileName() + ")" + (cond == null ? "" : ": it is under #if " + cond
                        + ", which only jextract's defines make true"));
                continue;
            }
            boolean offsets = model.probes().contains(name);
            checked++;
            GroupLayout layout = st.layout;
            List<String> p = new ArrayList<>();
            long size = c.getOrDefault("size", -1L), align = c.getOrDefault("align", -1L);
            if (size != layout.byteSize()) p.add("sizeof is " + size + " in C++, " + layout.byteSize() + " in the C view");
            Map<String, Long> java = new LinkedHashMap<>();
            for (MemoryLayout m : layout.memberLayouts()) {
                if (!(m instanceof PaddingLayout) && m.name().isPresent() && !m.name().get().startsWith("$anon$")) {
                    java.put(m.name().get(), layout.byteOffset(MemoryLayout.PathElement.groupElement(m.name().get())));
                }
            }
            for (Map.Entry<String, Long> f : c.entrySet()) {
                if (f.getKey().equals("size") || f.getKey().equals("align")) continue;
                Long offset = java.remove(f.getKey());
                if (offset == null) p.add(f.getKey() + " is at offset " + f.getValue() + " in C++, not in the C view");
                else if (!offset.equals(f.getValue())) {
                    p.add(f.getKey() + " is at offset " + f.getValue() + " in C++, " + offset + " in the C view");
                }
            }
            if (offsets) for (String f : java.keySet()) p.add(f + " is in the C view, not in C++");
            if (p.isEmpty() && align > layout.byteAlignment()) {      // also typedef struct {...} E ALIGN8: size 1
                st.layout = layout.withByteAlignment(align);                  // alignas(16) struct Block
                st.layoutExpr = st.layoutExpr + ".withByteAlignment(" + align + ")";
            } else if (align != layout.byteAlignment()) {
                p.add("alignof is " + align + " in C++, " + layout.byteAlignment() + " in the C view");
            }
            if (!p.isEmpty()) problems.add("struct " + name + ": " + String.join("; ", p));
        }
        if (!problems.isEmpty()) {
            throw new GenException("the C views lay out " + plural(problems.size(), "struct") + " differently from the C++"
                    + " compiler, so Java would read and write the wrong bytes:\n  " + String.join("\n  ", problems)
                    + "\nThe C++ compiler sees something jextract does not: a define (give it in providerDefines, which both"
                    + " get, not in safeWrapperCompilerOptions), an option that changes layouts (-m32, -fpack-struct), a"
                    + " #pragma or attribute the C view lost, or another header. See \"struct layouts differ\" in the"
                    + " README's Troubleshooting.");
        }
        if (checked > 0) {
            info.accept("RecordGen: " + plural(checked, "struct layout") + (checked == 1 ? " matches" : " match")
                    + " the C++ compiler's");
        }
    }

    /** SafeCalls: the template, with the class of the safe wrapper's error functions and one layout check per struct. */
    private String safeCalls(Model model, Types types, Jextract jx, Set<StructInfo> generated) throws IOException {
        String prefix = model.safePrefix();
        Class<?> errors = jx.declaring(prefix + "last_error_type");
        StringBuilder checks = new StringBuilder();
        for (String name : model.probes()) {
            StructInfo st = types.struct(name);
            Class<?> probe = jx.declaring(prefix + "layout_" + name);
            if (st == null || !generated.contains(st) || probe == null) continue;
            checks.append("        RecordSupport.checkLayout(\"").append(name).append("\", ").append(pkg).append(".types.").append(st.ref())
                    .append(".LAYOUT, ").append(probe.getName()).append("::").append(prefix).append("layout_")
                    .append(name).append(");\n");
        }
        Class<?> errno = jx.declaring(prefix + "last_errno");
        return template("internal", "SafeCalls")
                .replace("SafeHeader.last_error_", (errors != null ? errors.getName() : jextractPkg + ".unknown") + "." + prefix + "last_error_")
                .replace("SafeHeader.last_errno", (errno != null ? errno.getName() : jextractPkg + ".unknown") + "." + prefix + "last_errno")
                .replace("        // checkLayout(...) for each struct\n", checks);
    }

    /** A template: template/&lt;subpackage&gt;/&lt;name&gt;.java without its first line, in the base package. */
    private String template(String subpackage, String name) throws IOException {
        String file = "template/" + subpackage + "/" + name + ".java";
        try (InputStream in = RecordGen.class.getResourceAsStream(file)) {
            if (in == null) throw new GenException(file + " is missing next to RecordGen.class");
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return text.substring(text.indexOf('\n') + 1).replace("io.nativeffm.recordgen.template", pkg);
        }
    }

    private static String plural(long n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }
}
