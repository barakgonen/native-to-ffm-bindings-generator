package io.nativeffm.cpptoc;

import java.nio.file.Path;
import java.util.List;

/**
 * What the goal says when the safe wrapper does not compile, for compiler outputs of every kind: the machine (no
 * disk space, no permission, no memory, a crashed compiler), a missing header, the provider's header, the provider's
 * library, the generated code. Run by golden.sh (without TMPDIR), which compares what it prints.
 */
public final class CompileFailures {

    public static void main(String[] args) {
        List<Path> includes = List.of(Path.of("/p/provider/include"));
        Path source = Path.of("/p/target/safe-wrapper/src/fruitstore_safe.cpp");
        show("no space in /tmp (a user's build)", includes, source,
                "/p/target/safe-wrapper/src/fruitstore_safe.cpp:570:1: fatal error: error writing to /tmp/ccAoftZP.s: No space left on device",
                "  570 | }", "      | ^", "compilation terminated.");
        show("no space for the library", includes, source,
                "/usr/bin/ld: final link failed: No space left on device", "collect2: error: ld returned 1 exit status");
        show("no permission", includes, source,
                "/usr/bin/ld: cannot open output file /p/target/safe-wrapper/lib/libfruitstore_safe.so: Permission denied",
                "collect2: error: ld returned 1 exit status");
        show("no memory", includes, source, "c++: fatal error: Killed signal terminated program cc1plus",
                "compilation terminated.");
        show("a crashed compiler", includes, source,
                "/p/target/safe-wrapper/src/fruitstore_safe.cpp:12:1: internal compiler error: Segmentation fault");
        show("a missing header", includes, source,
                "/p/provider/include/fruit_store.hpp:3:10: fatal error: ledger.hpp: No such file or directory",
                "compilation terminated.");
        show("the provider's header", includes, source,
                "/p/provider/include/fruit_store_types.hpp:99:9: error: redeclaration of 'int SysTrack::a11'",
                "/p/provider/include/fruit_store_types.hpp:159:9: error: redeclaration of 'int SysTrack::aa11'");
        show("the provider's library", includes, source,
                "/usr/bin/ld: /tmp/ccQ.o: in function `safe_updateStore': fruitstore_safe.cpp:(.text+0x5e): undefined"
                        + " reference to `updateStore(int, Orange&)'", "collect2: error: ld returned 1 exit status");
        show("the generated code", includes, source,
                "/p/target/safe-wrapper/src/fruitstore_safe.cpp:42:5: error: 'safe_x' was not declared in this scope");
        show("something else", includes, source, "c++: something unexpected");
    }

    private static void show(String what, List<Path> includes, Path source, String... output) {
        System.out.println(what + ":\n  " + BuildSafeLib.compileFailure(List.of(output), includes, source, 1) + "\n");
    }
}
