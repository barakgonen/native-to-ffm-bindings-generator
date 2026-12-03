package io.nativeffm.maven;

import org.apache.maven.plugin.logging.Log;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Maven's log, kept: every line the goal logs (its settings, the build machine's details, the commands it runs and
 * their output, warnings, the error) also goes to {@code target/native-to-ffm-build.log}, written at the end of every
 * run, so a failed build can be investigated from one file (on a machine whose console cannot be copied, say).
 */
final class BuildLog implements Log {

    private final Log maven;
    private final List<String> lines = new ArrayList<>();

    BuildLog(Log maven) {
        this.maven = maven;
    }

    /** Writes what was logged, then {@code end} (the result), to {@code file}; best effort: never fails the build. */
    void write(Path file, String end) {
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, lines);
            Files.writeString(file, end + "\n", java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            maven.warn("cannot write " + file + " (" + e.getMessage() + ")");
        }
    }

    private synchronized void keep(String level, CharSequence content, Throwable error) {
        if (content != null) {
            for (String l : content.toString().split("\n", -1)) lines.add("[" + level + "] " + l);
        }
        if (error != null) {
            StringWriter trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            for (String l : trace.toString().split("\n")) lines.add("[" + level + "] " + l);
        }
    }

    @Override public boolean isDebugEnabled() { return maven.isDebugEnabled(); }
    @Override public void debug(CharSequence c) { keep("DEBUG", c, null); maven.debug(c); }
    @Override public void debug(CharSequence c, Throwable e) { keep("DEBUG", c, e); maven.debug(c, e); }
    @Override public void debug(Throwable e) { keep("DEBUG", null, e); maven.debug(e); }
    @Override public boolean isInfoEnabled() { return maven.isInfoEnabled(); }
    @Override public void info(CharSequence c) { keep("INFO", c, null); maven.info(c); }
    @Override public void info(CharSequence c, Throwable e) { keep("INFO", c, e); maven.info(c, e); }
    @Override public void info(Throwable e) { keep("INFO", null, e); maven.info(e); }
    @Override public boolean isWarnEnabled() { return maven.isWarnEnabled(); }
    @Override public void warn(CharSequence c) { keep("WARNING", c, null); maven.warn(c); }
    @Override public void warn(CharSequence c, Throwable e) { keep("WARNING", c, e); maven.warn(c, e); }
    @Override public void warn(Throwable e) { keep("WARNING", null, e); maven.warn(e); }
    @Override public boolean isErrorEnabled() { return maven.isErrorEnabled(); }
    @Override public void error(CharSequence c) { keep("ERROR", c, null); maven.error(c); }
    @Override public void error(CharSequence c, Throwable e) { keep("ERROR", c, e); maven.error(c, e); }
    @Override public void error(Throwable e) { keep("ERROR", null, e); maven.error(e); }
}
