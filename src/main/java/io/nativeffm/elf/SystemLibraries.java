package io.nativeffm.elf;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The library folders of this machine, as the dynamic linker searches them: /etc/ld.so.conf (and the files it
 * includes), then the default folders. Only to tell, at build time, whether a library the provider needs from the
 * system is there: the application's machine may differ.
 */
final class SystemLibraries {

    private static List<Path> dirs;

    private SystemLibraries() {
    }

    static Optional<Path> find(String name) {
        return dirs().stream().map(d -> d.resolve(name)).filter(Files::exists).findFirst();
    }

    static synchronized List<Path> dirs() {
        if (dirs == null) {
            Set<Path> found = new LinkedHashSet<>();
            readConf(Path.of("/etc/ld.so.conf"), found, 0);
            String multiarch = switch (System.getProperty("os.arch")) {
                case "amd64", "x86_64" -> "x86_64-linux-gnu";
                case "aarch64" -> "aarch64-linux-gnu";
                default -> System.getProperty("os.arch") + "-linux-gnu";
            };
            for (String d : List.of("/lib/" + multiarch, "/usr/lib/" + multiarch, "/lib64", "/usr/lib64", "/lib",
                    "/usr/lib")) {
                found.add(Path.of(d));
            }
            dirs = List.copyOf(found.stream().filter(Files::isDirectory).toList());
        }
        return dirs;
    }

    private static void readConf(Path conf, Set<Path> found, int depth) {
        if (depth > 8 || !Files.isRegularFile(conf)) return;
        List<String> lines;
        try {
            lines = Files.readAllLines(conf);
        } catch (IOException e) {
            return;
        }
        for (String raw : lines) {
            String line = raw.replaceFirst("#.*", "").strip();
            if (line.isEmpty()) continue;
            if (line.startsWith("include ")) {
                for (String pattern : line.substring(8).strip().split("\\s+")) {
                    Path p = conf.getParent().resolve(pattern);
                    Path dir = p.getParent();
                    if (dir == null || !Files.isDirectory(dir)) continue;
                    List<Path> files = new ArrayList<>();
                    try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, p.getFileName().toString())) {
                        s.forEach(files::add);
                    } catch (IOException e) {
                        continue;
                    }
                    files.sort(null);
                    for (Path f : files) readConf(f, found, depth + 1);
                }
            } else if (line.startsWith("/")) {
                found.add(Path.of(line.split("\\s+")[0]));
            }
        }
    }
}
