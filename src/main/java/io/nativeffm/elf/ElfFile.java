package io.nativeffm.elf;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the dynamic linker reads from a Linux shared library: its SONAME, the libraries it needs (DT_NEEDED, in
 * order), its RUNPATH/RPATH, the machine it is for, and the symbol versions it needs from each library
 * ({@code versions}: libc.so.6 -> [GLIBC_2.2.5, GLIBC_2.34], from DT_VERNEED). Read from the ELF file's dynamic
 * segment, without running anything (no readelf, no ldd): the build stays free of tools and of side effects.
 */
public record ElfFile(Path path, String soname, List<String> needed, List<String> runpath, int machine, boolean is64,
                      Map<String, List<String>> versions) {

    public static final int EM_386 = 3, EM_ARM = 40, EM_X86_64 = 62, EM_AARCH64 = 183, EM_RISCV = 243;

    private static final int PT_LOAD = 1, PT_DYNAMIC = 2;
    private static final int DT_NULL = 0, DT_NEEDED = 1, DT_STRTAB = 5, DT_STRSZ = 10, DT_SONAME = 14, DT_RPATH = 15,
            DT_RUNPATH = 29, DT_VERNEED = 0x6ffffffe, DT_VERNEEDNUM = 0x6fffffff;

    /** Not an ELF shared library (a linker script named libfoo.so, a truncated file...). */
    public static final class NotElf extends IOException {
        NotElf(Path path, String why) {
            super(path + " is not an ELF shared library: " + why);
        }
    }

    public static ElfFile read(Path path) throws IOException {
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer ident = read(ch, 0, 16, ByteOrder.LITTLE_ENDIAN, path);
            if (ident.getInt(0) != 0x464C457F) throw new NotElf(path, "no ELF magic");
            boolean is64 = switch (ident.get(4)) {
                case 1 -> false;
                case 2 -> true;
                default -> throw new NotElf(path, "unknown ELF class " + ident.get(4));
            };
            ByteOrder order = switch (ident.get(5)) {
                case 1 -> ByteOrder.LITTLE_ENDIAN;
                case 2 -> ByteOrder.BIG_ENDIAN;
                default -> throw new NotElf(path, "unknown byte order " + ident.get(5));
            };
            ByteBuffer h = read(ch, 0, is64 ? 64 : 52, order, path);
            int type = Short.toUnsignedInt(h.getShort(16));
            if (type != 3) throw new NotElf(path, "type " + type + " (3, a shared object, expected)");
            int machine = Short.toUnsignedInt(h.getShort(18));
            long phoff = is64 ? h.getLong(32) : Integer.toUnsignedLong(h.getInt(28));
            int phentsize = Short.toUnsignedInt(h.getShort(is64 ? 54 : 42));
            int phnum = Short.toUnsignedInt(h.getShort(is64 ? 56 : 44));
            ByteBuffer ph = read(ch, phoff, (long) phentsize * phnum, order, path);

            List<long[]> loads = new ArrayList<>();                 // {vaddr, offset, filesz}
            long dynOffset = -1, dynSize = 0;
            for (int i = 0; i < phnum; i++) {
                int b = i * phentsize;
                int pType = ph.getInt(b);
                long offset = is64 ? ph.getLong(b + 8) : Integer.toUnsignedLong(ph.getInt(b + 4));
                long vaddr = is64 ? ph.getLong(b + 16) : Integer.toUnsignedLong(ph.getInt(b + 8));
                long filesz = is64 ? ph.getLong(b + 32) : Integer.toUnsignedLong(ph.getInt(b + 16));
                if (pType == PT_LOAD) loads.add(new long[]{vaddr, offset, filesz});
                if (pType == PT_DYNAMIC) {
                    dynOffset = offset;
                    dynSize = filesz;
                }
            }
            if (dynOffset < 0) return new ElfFile(path, null, List.of(), List.of(), machine, is64, Map.of());  // static

            ByteBuffer dyn = read(ch, dynOffset, dynSize, order, path);
            int entry = is64 ? 16 : 8;
            long strtab = -1, strsz = 0, soname = -1, rpath = -1, runpath = -1, verneed = -1, verneedNum = 0;
            List<Long> needed = new ArrayList<>();
            for (int at = 0; at + entry <= dynSize; at += entry) {
                long tag = is64 ? dyn.getLong(at) : dyn.getInt(at);
                long val = is64 ? dyn.getLong(at + 8) : Integer.toUnsignedLong(dyn.getInt(at + 4));
                if (tag == DT_NULL) break;
                if (tag == DT_NEEDED) needed.add(val);
                else if (tag == DT_STRTAB) strtab = val;
                else if (tag == DT_STRSZ) strsz = val;
                else if (tag == DT_SONAME) soname = val;
                else if (tag == DT_RPATH) rpath = val;
                else if (tag == DT_RUNPATH) runpath = val;
                else if (tag == DT_VERNEED) verneed = val;
                else if (tag == DT_VERNEEDNUM) verneedNum = val;
            }
            if (strtab < 0) throw new NotElf(path, "a dynamic segment without a string table");
            long strOffset = fileOffset(loads, strtab);
            if (strOffset < 0) throw new NotElf(path, "the string table is in no loaded segment");
            ByteBuffer str = read(ch, strOffset, strsz, order, path);

            // DT_VERNEED: a list of Elf_Verneed {version, cnt, file, aux, next}, each with cnt Elf_Vernaux
            // {hash, flags, other, name, next}; the same layout in 32 and 64 bits
            Map<String, List<String>> versions = new LinkedHashMap<>();
            long need = verneed >= 0 ? fileOffset(loads, verneed) : -1;
            for (long n = 0; need >= 0 && n < verneedNum && n < 1024; n++) {
                ByteBuffer vn = read(ch, need, 16, order, path);
                String file = string(str, Integer.toUnsignedLong(vn.getInt(4)), path);
                int count = Short.toUnsignedInt(vn.getShort(2));
                long aux = need + Integer.toUnsignedLong(vn.getInt(8));
                List<String> names = new ArrayList<>();
                for (int a = 0; a < count && a < 1024; a++) {
                    ByteBuffer va = read(ch, aux, 16, order, path);
                    names.add(string(str, Integer.toUnsignedLong(va.getInt(8)), path));
                    long next = Integer.toUnsignedLong(va.getInt(12));
                    if (next == 0) break;
                    aux += next;
                }
                versions.put(file, List.copyOf(names));
                long next = Integer.toUnsignedLong(vn.getInt(12));
                if (next == 0) break;
                need += next;
            }

            List<String> names = new ArrayList<>();
            for (long n : needed) names.add(string(str, n, path));
            long paths = runpath >= 0 ? runpath : rpath;            // RUNPATH wins, as for the dynamic linker
            List<String> dirs = new ArrayList<>();
            if (paths >= 0) {
                for (String d : string(str, paths, path).split(":")) if (!d.isEmpty()) dirs.add(d);
            }
            return new ElfFile(path, soname >= 0 ? string(str, soname, path) : null, List.copyOf(names),
                    List.copyOf(dirs), machine, is64, Collections.unmodifiableMap(versions));
        }
    }

    /** x86-64, aarch64, ...: the machine's name, as in the jar's platform folders. */
    public String machineName() {
        return machineName(machine);
    }

    public static String machineName(int machine) {
        return switch (machine) {
            case EM_X86_64 -> "x86_64";
            case EM_AARCH64 -> "aarch64";
            case EM_386 -> "x86 (32-bit)";
            case EM_ARM -> "arm (32-bit)";
            case EM_RISCV -> "riscv";
            default -> "machine " + machine;
        };
    }

    /** The ELF machine of the JVM running this: what a library must be built for to be loaded into it. */
    public static int jvmMachine() {
        return switch (System.getProperty("os.arch")) {
            case "amd64", "x86_64" -> EM_X86_64;
            case "aarch64", "arm64" -> EM_AARCH64;
            case "riscv64" -> EM_RISCV;
            default -> -1;
        };
    }

    /** A virtual address -> its offset in the file, through the loaded segments; -1 if none has it. */
    private static long fileOffset(List<long[]> loads, long address) {
        for (long[] l : loads) if (address >= l[0] && address < l[0] + l[2]) return address - l[0] + l[1];
        return -1;
    }

    private static ByteBuffer read(FileChannel ch, long offset, long size, ByteOrder order, Path path) throws IOException {
        if (offset < 0 || size < 0 || size > Integer.MAX_VALUE || offset + size > ch.size()) {
            throw new NotElf(path, "a header points outside the file");
        }
        ByteBuffer b = ByteBuffer.allocate((int) size).order(order);
        while (b.hasRemaining()) {
            if (ch.read(b, offset + b.position()) < 0) throw new NotElf(path, "truncated");
        }
        return b.flip();
    }

    private static String string(ByteBuffer str, long at, Path path) throws NotElf {
        if (at < 0 || at >= str.limit()) throw new NotElf(path, "a name outside the string table");
        int end = (int) at;
        while (end < str.limit() && str.get(end) != 0) end++;
        byte[] bytes = new byte[end - (int) at];
        str.get((int) at, bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
