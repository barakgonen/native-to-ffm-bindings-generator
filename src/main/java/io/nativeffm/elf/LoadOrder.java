package io.nativeffm.elf;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The native libraries a provider library needs, found in the provider's folder, and the order to load them in:
 * each library after the ones it needs. The libraries it needs from the system (libc, libstdc++...) are listed, and
 * left to the system's dynamic linker.
 * <p>
 * A library's dependencies are its DT_NEEDED entries, looked up, like the dynamic linker does, in its own
 * {@code $ORIGIN}-relative RUNPATH, then in the provider's folders. A name not found there is the system's. Loading
 * each library by its full path, after the ones it needs, is what lets the dynamic linker match a DT_NEEDED entry to
 * a library already loaded (by its SONAME), without LD_LIBRARY_PATH or an rpath in the provider's libraries.
 * <p>
 * Also a command line tool, to see what a provider's library brings:
 * <pre>
 * java -cp native-to-ffm-bindings-generator.jar io.nativeffm.elf.LoadOrder provider/lib/libdevreg.so [search-dir...]
 * </pre>
 */
public final class LoadOrder {

    /**
     * A library to bundle and load: {@code name} is what the dynamic linker knows it by (the DT_NEEDED name the
     * libraries that need it use, which is its SONAME; for a root, its SONAME or its file name), {@code file} where
     * it is now.
     */
    public record Library(String name, Path file, ElfFile elf) {
    }

    /**
     * {@code libraries}: in load order, the roots after what they need. {@code system}: the names left to the
     * system, with the library that needs each. {@code warnings}: what may not work where the application runs.
     */
    public record Result(List<Library> libraries, Map<String, String> system, List<String> warnings) {
    }

    /** A library that cannot be used: built for another machine, not a shared library, two files with one name. */
    public static final class Problem extends Exception {
        public Problem(String message) {
            super(message);
        }
    }

    /**
     * The system's runtime: one per process, never bundled, even when the provider ships a copy in its folder (a
     * second libstdc++ or libc next to the JVM's does not work: the dynamic linker gives everyone the first).
     */
    static final Set<String> SYSTEM_RUNTIME = Set.of("libc.so.6", "libm.so.6", "libdl.so.2", "libpthread.so.0",
            "librt.so.1", "libresolv.so.2", "libutil.so.1", "libanl.so.1", "libcrypt.so.1", "libcrypt.so.2",
            "ld-linux-x86-64.so.2", "ld-linux-aarch64.so.1", "libstdc++.so.6", "libgcc_s.so.1", "libatomic.so.1");

    private final List<Path> searchDirs;
    private final int machine;
    private final List<Library> order = new ArrayList<>();
    private final Map<Path, Library> done = new HashMap<>();         // by real path
    private final Set<Path> visiting = new HashSet<>();
    private final Map<String, Path> byName = new HashMap<>();
    private final Map<String, String> system = new LinkedHashMap<>();
    private final Set<String> warnings = new LinkedHashSet<>();

    private LoadOrder(List<Path> searchDirs, int machine) {
        this.searchDirs = searchDirs;
        this.machine = machine;
    }

    /**
     * @param roots      the libraries to load, in this order, each after what it needs: the provider library (and
     *                   libraries it loads itself, with dlopen, before it)
     * @param searchDirs where the provider's libraries are (its library folder)
     * @param machine    the ELF machine every library must be built for ({@link ElfFile#jvmMachine()}), or -1
     */
    public static Result resolve(List<Path> roots, List<Path> searchDirs, int machine) throws IOException, Problem {
        LoadOrder o = new LoadOrder(searchDirs, machine);
        for (Path root : roots) {
            ElfFile elf = o.elf(root);
            o.visit(root, elf.soname() != null ? elf.soname() : root.getFileName().toString(), null);
        }
        return new Result(List.copyOf(o.order), Collections.unmodifiableMap(o.system), List.copyOf(o.warnings));
    }

    private void visit(Path file, String name, String neededBy) throws IOException, Problem {
        Path real = file.toRealPath();
        if (done.containsKey(real)) {
            Library seen = done.get(real);
            if (!seen.name().equals(name)) {
                warnings.add(seen.name() + " is also needed as " + name + (neededBy == null ? "" : " (by " + neededBy
                        + ")") + ": it is bundled once, as " + seen.name());
            }
            return;
        }
        if (!visiting.add(real)) return;                               // a cycle: the linker breaks it the same way
        ElfFile elf = elf(file);
        Path dir = file.toAbsolutePath().getParent();
        for (String need : elf.needed()) {
            if (SYSTEM_RUNTIME.contains(need)) {
                system.putIfAbsent(need, name);
                if (find(need, elf, dir).isPresent()) {
                    warnings.add("the provider ships " + need + " in its folder: it is not bundled, the system's is used"
                            + " (a process has one " + need + "; another next to the JVM's does not work). The system"
                            + " must be as new as the provider's copy: the build's \"runs where the system has at least\""
                            + " says what it needs");
                }
                continue;
            }
            Optional<Path> found = need.contains("/") ? Optional.empty() : find(need, elf, dir);
            if (found.isPresent()) {
                visit(found.get(), need, name);
            } else {
                system.putIfAbsent(need, name);
                if (!need.contains("/") && SystemLibraries.find(need).isEmpty()) {
                    warnings.add(need + " (needed by " + name + ") is neither in the provider's folders nor in this"
                            + " machine's library folders: put it into the provider's library folder (or name its"
                            + " folder in providerLibrarySearchDirs) to bundle it, or install it where the application"
                            + " runs");
                }
            }
        }
        if (neededBy != null && elf.soname() == null) {
            warnings.add(name + " (needed by " + neededBy + ") has no SONAME: loaded first, it is still not matched to "
                    + neededBy + "'s DT_NEEDED entry, so " + neededBy + " finds it only through its RUNPATH or"
                    + " LD_LIBRARY_PATH. Ask the provider for a library linked with -Wl,-soname," + name);
        } else if (neededBy != null && !elf.soname().equals(name)) {
            warnings.add(neededBy + " needs " + name + ", whose SONAME is " + elf.soname() + ": the dynamic linker"
                    + " matches it only through " + neededBy + "'s RUNPATH or LD_LIBRARY_PATH");
        }
        Path other = byName.putIfAbsent(name, real);
        if (other != null && !other.equals(real)) {
            throw new Problem("two libraries are named " + name + ": " + other + " and " + real);
        }
        visiting.remove(real);
        Library library = new Library(name, file, elf);
        done.put(real, library);
        order.add(library);
    }

    /** Where the dynamic linker would find {@code need} for this library: its $ORIGIN RUNPATH, then the provider's. */
    private Optional<Path> find(String need, ElfFile elf, Path dir) {
        List<Path> dirs = new ArrayList<>();
        for (String r : elf.runpath()) {
            if (r.startsWith("$ORIGIN") || r.startsWith("${ORIGIN}")) {
                dirs.add(dir.resolve(r.replaceFirst("^\\$\\{?ORIGIN}?/?", "")).normalize());
            }
        }
        dirs.addAll(searchDirs);
        return dirs.stream().map(d -> d.resolve(need)).filter(Files::isRegularFile).findFirst();
    }

    private ElfFile elf(Path file) throws IOException, Problem {
        ElfFile elf;
        try {
            elf = ElfFile.read(file);
        } catch (ElfFile.NotElf e) {
            throw new Problem(e.getMessage());
        }
        if (machine >= 0 && elf.machine() != machine) {
            throw new Problem(file + " is built for " + elf.machineName() + ", and this build is for "
                    + ElfFile.machineName(machine) + ": it cannot be loaded into this JVM");
        }
        if (!elf.is64()) throw new Problem(file + " is a 32-bit library: it cannot be loaded into a 64-bit JVM");
        return elf;
    }

    /**
     * The provider's library among the lib*.so files of a folder: the one that no other library there needs
     * (directly or not). Libraries named in {@code exclude} do not count.
     *
     * @return the candidates: one is the provider library; none or several, the caller asks the user
     */
    public static List<Path> topLibraries(Path dir, Set<String> exclude) throws IOException {
        // lib*.so, and versioned files (libfoo.so.1) for SDKs that ship no unversioned link; one name per real file:
        // lib<x>.so if there is one, else the shortest name (its SONAME, usually)
        Map<Path, Path> byReal = new LinkedHashMap<>();
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "lib*.so*")) {
            for (Path p : s) {
                String n = p.getFileName().toString();
                if (Files.isRegularFile(p) && n.matches("lib.+\\.so(\\.[0-9][0-9.]*)?") && !exclude.contains(n)
                        && !SYSTEM_RUNTIME.contains(n)) {
                    files.add(p);
                }
            }
        }
        files.sort(java.util.Comparator.comparing((Path p) -> !p.getFileName().toString().endsWith(".so"))
                .thenComparing(p -> p.getFileName().toString().length()).thenComparing(Path::toString));
        for (Path p : files) byReal.putIfAbsent(p.toRealPath(), p);
        List<Path> candidates = new ArrayList<>(byReal.values());
        candidates.sort(null);
        Set<Path> needed = new HashSet<>();
        List<Path> libraries = new ArrayList<>();
        for (Path c : candidates) {
            try {
                Result r = resolve(List.of(c), List.of(dir), -1);
                libraries.add(c);
                for (Library l : r.libraries()) if (!l.file().equals(c)) needed.add(l.file().toRealPath());
            } catch (Problem notALibrary) {
                // a linker script named libfoo.so, say: not the provider's library
            }
        }
        List<Path> top = new ArrayList<>();
        for (Path l : libraries) if (!needed.contains(l.toRealPath())) top.add(l);
        return top;
    }

    /**
     * The oldest system the libraries run on: for each library they need from the system (one not in
     * {@code bundled}), the newest symbol version of each kind any of them needs, in the order first seen:
     * libc.so.6 -> [GLIBC_2.34], libstdc++.so.6 -> [GLIBCXX_3.4.29, CXXABI_1.3.9]. A machine whose libraries are
     * older cannot load them ("version `GLIBC_2.34' not found").
     */
    public static Map<String, List<String>> minimumSystem(List<ElfFile> libraries, Set<String> bundled) {
        Map<String, Map<String, String>> newest = new LinkedHashMap<>();          // file -> kind -> version
        for (ElfFile elf : libraries) {
            for (Map.Entry<String, List<String>> need : elf.versions().entrySet()) {
                if (bundled.contains(need.getKey())) continue;
                Map<String, String> kinds = newest.computeIfAbsent(need.getKey(), k -> new LinkedHashMap<>());
                for (String version : need.getValue()) {
                    java.util.regex.Matcher m = VERSION.matcher(version);
                    if (!m.matches()) continue;                                    // GLIBC_PRIVATE
                    kinds.merge(m.group(1), version, (a, b) -> compareVersions(a, b) >= 0 ? a : b);
                }
            }
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        newest.forEach((file, kinds) -> {
            if (!kinds.isEmpty()) result.put(file, List.copyOf(kinds.values()));
        });
        return Collections.unmodifiableMap(result);
    }

    /**
     * The newest version of each kind, across the libraries: "GLIBC_2.35, GLIBCXX_3.4.29, CXXABI_1.3.9, GCC_3.0"
     * (libc.so.6 and libm.so.6 are one glibc: the system needs the newest either needs), or "".
     */
    public static String summarize(Map<String, List<String>> minimumSystem) {
        Map<String, String> kinds = new LinkedHashMap<>();
        for (List<String> versions : minimumSystem.values()) {
            for (String v : versions) {
                java.util.regex.Matcher m = VERSION.matcher(v);
                if (m.matches()) kinds.merge(m.group(1), v, (a, b) -> compareVersions(a, b) >= 0 ? a : b);
            }
        }
        List<String> order = new ArrayList<>(kinds.values());
        order.sort(java.util.Comparator.comparingInt(v -> List.of("GLIBC", "GLIBCXX", "CXXABI", "GCC").indexOf(
                v.substring(0, v.lastIndexOf('_'))) & Integer.MAX_VALUE));
        return String.join(", ", order);
    }

    /** "libc.so.6 GLIBC_2.34; libstdc++.so.6 GLIBCXX_3.4.29, CXXABI_1.3.9", or "" */
    public static String describe(Map<String, List<String>> minimumSystem) {
        List<String> parts = new ArrayList<>();
        minimumSystem.forEach((file, versions) -> parts.add(file + " " + String.join(", ", versions)));
        return String.join("; ", parts);
    }

    private static final java.util.regex.Pattern VERSION = java.util.regex.Pattern.compile("(.*)_([0-9]+(?:\\.[0-9]+)*)");

    /** GLIBC_2.34 vs GLIBC_2.2.5: by their numbers. */
    static int compareVersions(String a, String b) {
        java.util.regex.Matcher ma = VERSION.matcher(a), mb = VERSION.matcher(b);
        if (!ma.matches() || !mb.matches()) return a.compareTo(b);
        String[] x = ma.group(2).split("\\."), y = mb.group(2).split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (c != 0) return c;
        }
        return 0;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].startsWith("-")) {
            System.out.println("usage: LoadOrder <library.so> [search-dir...]   (default search dir: the library's folder)");
            return;
        }
        Path lib = Path.of(args[0]);
        List<Path> dirs = new ArrayList<>();
        for (int i = 1; i < args.length; i++) dirs.add(Path.of(args[i]));
        if (dirs.isEmpty()) dirs.add(lib.toAbsolutePath().getParent());
        Result r;
        try {
            r = resolve(List.of(lib), dirs, ElfFile.jvmMachine());
        } catch (Problem p) {
            System.out.println("error: " + p.getMessage());
            System.exit(1);
            return;
        }
        System.out.println("load order (bundled, each after what it needs):");
        for (Library l : r.libraries()) System.out.printf("  %-28s %s%n", l.name(), l.file());
        System.out.println("from the system:");
        r.system().forEach((name, by) -> System.out.printf("  %-28s %s (needed by %s)%n", name,
                SystemLibraries.find(name).map(Path::toString).orElse("NOT FOUND"), by));
        String floor = describe(minimumSystem(r.libraries().stream().map(Library::elf).toList(),
                new HashSet<>(r.libraries().stream().map(Library::name).toList())));
        if (!floor.isEmpty()) {
            System.out.println("runs where the system has at least: " + summarize(minimumSystem(
                    r.libraries().stream().map(Library::elf).toList(),
                    new HashSet<>(r.libraries().stream().map(Library::name).toList()))) + " (" + floor + ")");
        }
        for (String w : r.warnings()) System.out.println("warning: " + w);
    }
}
