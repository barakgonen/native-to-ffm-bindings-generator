package io.nativeffm.maven;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * A SHA-256 over what the generation depends on, for the goal's up-to-date check. Inputs count by content (a header
 * that is touched but not changed does not regenerate); outputs by path, size and modification time (a generated file
 * that was edited or deleted does).
 */
final class Fingerprint {

    private final MessageDigest digest;

    Fingerprint() {
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("no SHA-256 in this JDK", e);
        }
    }

    Fingerprint add(String key, String value) {
        update(key);
        update(value);
        return this;
    }

    /** A file, by its content. */
    Fingerprint addFile(String key, Path file) throws IOException {
        update(key);
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return this;
    }

    /** Every file in a folder, by its path in the folder and its content. */
    Fingerprint addTree(String key, Path dir) throws IOException {
        update(key + " " + dir);
        for (Path f : files(dir)) addFile(dir.relativize(f).toString(), f);
        return this;
    }

    /**
     * What a generated API is: its C views (the include folder CppToC wrote), by name and content, so the same
     * headers give the same id on every machine and platform. 16 hex digits.
     */
    static String ofApi(Path cViews) throws IOException {
        Fingerprint f = new Fingerprint();
        for (Path file : files(cViews)) f.addFile(cViews.relativize(file).toString(), file);
        return f.hex().substring(0, 16);
    }

    String hex() {
        return HexFormat.of().formatHex(digest.digest());
    }

    static String of(String text) {
        return new Fingerprint().add("", text).hex();
    }

    /** The plugin's own code: its jar's content (or, run from classes, their paths, sizes and times). */
    static String ofCode(Class<?> type) throws IOException {
        Path location;
        try {
            location = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | NullPointerException | SecurityException e) {
            return "unknown";
        }
        if (Files.isRegularFile(location)) return new Fingerprint().addFile("jar", location).hex();
        return outputs(List.of(location));
    }

    /** An executable (jextract), on the PATH or by its path: where it really is, its size and time. */
    static String ofExecutable(String command) throws IOException {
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
        if (found == null || !Files.exists(found)) return command;
        Path real = found.toRealPath();
        return real + " " + Files.size(real) + " " + Files.getLastModifiedTime(real).toMillis();
    }

    /** Folders the goal wrote: every file's path, size and modification time. */
    static String outputs(List<Path> dirs) throws IOException {
        Fingerprint f = new Fingerprint();
        for (Path d : new LinkedHashSet<>(dirs)) {
            if (!Files.isDirectory(d)) {
                f.add("missing", d.toString());
                continue;
            }
            f.add("dir", d.toString());
            for (Path file : files(d)) {
                f.add(d.relativize(file).toString(), Files.size(file) + " " + Files.getLastModifiedTime(file).toMillis());
            }
        }
        return f.hex();
    }

    private static List<Path> files(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private void update(String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        digest.update((byte) (bytes.length >>> 24));
        digest.update((byte) (bytes.length >>> 16));
        digest.update((byte) (bytes.length >>> 8));
        digest.update((byte) bytes.length);
        digest.update(bytes);
    }

    /** The last generation's fingerprints, in a file in target/: up to date when both still match. */
    record State(Path file, String inputs, List<Path> outputDirs) {

        boolean upToDate() throws IOException {
            if (!Files.isRegularFile(file)) return false;
            Properties last = new Properties();
            try (InputStream in = Files.newInputStream(file)) {
                last.load(in);
            }
            return inputs.equals(last.getProperty("inputs")) && outputs(outputDirs).equals(last.getProperty("outputs"));
        }

        /** Before generating: if it fails half way, the next build must not think it is up to date. */
        void forget() throws IOException {
            Files.deleteIfExists(file);
        }

        void record() throws IOException {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, "# native-to-ffm: what the last generation was made from, and what it wrote\n"
                    + "inputs=" + inputs + "\noutputs=" + outputs(outputDirs) + "\n");
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        }
    }
}
