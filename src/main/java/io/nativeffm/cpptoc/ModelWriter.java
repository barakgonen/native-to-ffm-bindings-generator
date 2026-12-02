package io.nativeffm.cpptoc;

import io.nativeffm.cpptoc.Ast.*;
import io.nativeffm.cpptoc.Lexer.Tok;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.nativeffm.cpptoc.Words.PRIM_WORDS;

/**
 * Writes &lt;name&gt;_model.json: everything RecordGen needs to know about the bridged headers, so that it never
 * parses C. For each bridged header its Java class, types, wrapper functions and integer constants; every struct with
 * its fields' types; every enum with its constants; every wrapper function with its parameters and result as the
 * safe wrapper header declares them (references are pointers, by-value structs const pointers) plus how the provider
 * declares them (a C++ reference, a struct by value), the size of array parameters, and the preprocessor condition
 * it is declared under ("if": jextract leaves out what the condition excludes on its platform).
 * <p>
 * A type is {"type": base name, "ptr": pointer depth, "const": const pointee, "char": the base is char (through
 * typedefs), "fn": a function pointer}. "opaques" are the structs and classes C sees only through pointers (with
 * why: virtual functions, bit-fields...), which Java gets as typed handles. RecordGen takes struct layouts and the
 * downcall methods from jextract.
 */
final class ModelWriter {

    /** #define NAME &lt;integer literal&gt;: the constants Java gets. */
    private static final Pattern INT_DEFINE = Pattern.compile(
            "(?m)^\\s*#\\s*define\\s+(\\w+)\\s+\\(?\\s*(-?(?:0[xX][0-9a-fA-F]+|\\d+))[uUlL]*\\s*\\)?\\s*$");

    private final Translation tr;
    private final Map<Header, String> cViews;
    /** Every integer #define of the C views, for array sizes given by name. */
    private final Map<String, Long> defines = new LinkedHashMap<>();

    ModelWriter(Translation tr, Map<Header, String> cViews) {
        this.tr = tr;
        this.cViews = cViews;
        cViews.keySet().stream().sorted(Comparator.comparing(u -> Translation.cHeaderName(u.rel)))
                .forEach(u -> intDefines(cViews.get(u)).forEach(defines::putIfAbsent));
    }

    String json(List<Fn> fns, List<StructDef> probed) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("safePrefix", tr.prefix);
        m.put("headers", headers());
        m.put("structs", tr.structs.values().stream().filter(s -> s.u.needed && s.opaque == null && !s.isUnion)
                .map(s -> (Object) (s.conds.isEmpty() ? map("name", s.cName, "fields", fields(s))
                        : map("name", s.cName, "if", String.join(" && ", s.conds), "fields", fields(s)))).toList());
        m.put("opaques", tr.structs.values().stream()                    // Java gets them as typed handles
                .filter(s -> s.u.needed && s.opaque != null && !s.isUnion && s.cName != null)
                .map(s -> (Object) map("name", s.cName, "reason", s.opaque)).toList());
        m.put("enums", enums());
        m.put("probes", probed.stream().map(s -> s.cName).toList());
        m.put("functions", fns.stream().map(this::function).toList());
        return Json.write(m);
    }

    /** The bridged headers: the Java class of each, and what goes into it. */
    private List<Object> headers() {
        List<Object> r = new ArrayList<>();
        for (Header u : tr.units.values().stream().filter(x -> x.bridged).sorted(Comparator.comparing(x -> x.rel)).toList()) {
            List<String> types = new ArrayList<>();
            for (StructDef x : tr.structs.values()) if (x.u == u && x.opaque == null && !x.isUnion) types.add(x.cName);
            for (EnumDef x : tr.allEnums) if (x.u == u && x.cName != null && !x.small) types.add(x.cName);
            Map<String, Long> constants = new LinkedHashMap<>(intDefines(cViews.get(u)));
            r.add(map("file", Translation.cHeaderName(u.rel), "javaClass", u.javaClass, "types", types,
                    "functions", tr.functions.stream().filter(f -> f.u == u && f.safe).map(f -> f.safeName).toList(),
                    "constants", constants));
        }
        return r;
    }

    private static Map<String, Long> intDefines(String cView) {
        Map<String, Long> r = new LinkedHashMap<>();
        Matcher m = INT_DEFINE.matcher(cView.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " "));
        while (m.find()) {
            try {
                r.putIfAbsent(m.group(1), Long.decode(m.group(2)));
            } catch (NumberFormatException e) {
                // not a plain integer literal
            }
        }
        return r;
    }

    private List<Object> fields(StructDef s) {
        List<Object> r = new ArrayList<>();
        for (FieldDef f : s.fieldDefs) {
            Map<String, Object> m = type(f.spec().base(), f.ptr(), f.spec().constBase(), f.funcPtr());
            m.put("name", f.name());
            m.put("decl", f.decl());
            if (f.anon() != null) m.put("anon", fields(f.anon()));
            r.add(reorder(m, "name"));
        }
        return r;
    }

    private List<Object> enums() {
        List<Object> r = new ArrayList<>();
        for (EnumDef en : tr.allEnums) {
            if (!en.u.needed || en.cName == null || en.small) continue;
            Set<String> names = new LinkedHashSet<>();
            String name = en.cName;
            for (var td : tr.typedefs.entrySet()) {                // typedef enum color_e Color: Java calls it Color
                TypeInfo ti = target(td.getValue());
                if (ti != null && ti.ptr() == 0 && (ti.base().equals(en.cName) || ti.base().equals(en.tag))) {
                    if (name.equals(en.tag) && names.isEmpty()) name = td.getKey();
                    names.add(td.getKey());
                }
            }
            names.add(en.cName);
            if (en.tag != null) names.add(en.tag);
            List<Object> constants = new ArrayList<>();
            for (int[] c : en.constants) {
                String bare = en.u.t(c[0]).text();
                constants.add(map("name", en.cNames.get(bare), "value", en.localSyms.get(bare).value()));
            }
            Set<String> all = new LinkedHashSet<>(List.of(name));
            all.addAll(names);
            r.add(map("name", name, "names", List.copyOf(all), "constants", constants));
        }
        return r;
    }

    private Map<String, Object> function(Fn f) {
        List<Object> params = new ArrayList<>();
        for (Param p : f.params) {
            Header u = f.u;
            List<int[]> dims = new ArrayList<>();                 // T a[N][M]: [N], [M]
            for (int end = p.typeTo; u.t(end).is("]"); ) {
                int j = end, depth = 0;
                for (; j >= p.from; j--) {
                    if (u.t(j).is("]")) depth++;
                    if (u.t(j).is("[") && --depth == 0) break;
                }
                dims.addFirst(new int[]{j, end});
                end = u.prevSig(j);
            }
            int ptr = p.type.ptr() + (p.byValueStruct ? 1 : 0) - (p.constRefValue ? 1 : 0) + dims.size();
            Map<String, Object> m = type(p.type.base(), ptr, p.type.constBase() || p.byValueStruct, p.funcPtr);
            m.put("name", p.name);
            m.put("ref", p.ref);
            m.put("byValue", p.byValueStruct);
            m.put("array", arraySize(f, p, dims));
            Map<String, Object> sig = p.funcPtr ? signature(u, p.from, p.typeTo, null)
                    : dims.isEmpty() && p.type.ptr() == 0 ? typedefSignature(p.type.base()) : null;
            if (sig != null) m.put("sig", sig);                   // a callback: Java gets an interface for it
            params.add(reorder(m, "name"));
        }
        boolean hasResult = tr.safe.hasResult(f);
        return map("safe", f.safeName, "provider", f.qualified(), "decl", tr.safe.wraps(f).replace("*/", "* /").strip(),
                "if", f.conds.isEmpty() ? null : String.join(" && ", f.conds),
                "result", hasResult ? type(f.ret.base(), f.ret.ptr(), f.ret.constBase(), false) : null, "params", params);
    }

    /** The signature of a function pointer type named by typedef or using (through typedef chains), or null. */
    private Map<String, Object> typedefSignature(String name) {
        String n = name;
        for (int i = 0; i < 16; i++) {
            TypedefDef td = tr.typedefs.get(n);
            if (td == null || td.unsupported != null) return null;
            TypeInfo ti = target(td);
            if (ti == null) return null;
            if (ti.funcPtr()) return signature(td.u, td.typeFrom, td.typeTo, name);
            if (ti.ptr() != 0) return null;
            n = ti.base();                                        // typedef Callback Handler;
        }
        return null;
    }

    /**
     * The signature of the function pointer declared in [from, to] of u ("R (*name)(params)", "R (*)(params)"):
     * {"name": the typedef's name or null, "result": a type or null for void, "params": [types, with "name" and
     * "ref"]}. null if it is not exactly a pointer to a function, or a type in it has no C form (std::, a template,
     * a variadic or nested function pointer): such a callback stays a MemorySegment.
     */
    private Map<String, Object> signature(Header u, int from, int to, String typedefName) {
        int open = -1;
        for (int i = from; i <= to; i++) {
            if (u.t(i).is("(")) {
                open = i;
                break;
            }
        }
        if (open < 0) return null;
        int close = u.skipBalanced(open) - 1, stars = 0;
        for (int i = open + 1; i < close; i++) {
            if (u.t(i).is("*")) stars++;
            else if (u.t(i).is("(") || u.t(i).is("[")) return null;
        }
        int pOpen = u.sig(close + 1);
        if (stars != 1 || pOpen > to || !u.t(pOpen).is("(")) return null;
        int pClose = u.skipBalanced(pOpen) - 1;
        TypeInfo ret = tr.resolver.typeInfo(u, from, u.prevSig(open), -1);
        if (ret.unsupported() != null || ret.funcPtr()) return null;
        List<int[]> ranges = new ArrayList<>();
        int start = pOpen + 1, depth = 0;
        for (int i = pOpen + 1; i <= pClose; i++) {
            Tok x = u.t(i);
            if (i == pClose || x.is(",") && depth == 0) {
                ranges.add(new int[]{u.sig(start), u.prevSig(i)});
                start = i + 1;
            } else if (x.is("(") || x.is("[") || x.is("<")) {
                depth++;
            } else if (x.is(")") || x.is("]") || x.is(">")) {
                depth--;
            }
        }
        List<Object> params = new ArrayList<>();
        for (int[] r : ranges) {
            int a = r[0], b = r[1];
            if (a > b) continue;
            if (a == b && u.t(a).is("void") && ranges.size() == 1) continue;
            if (u.t(b).is("...")) return null;
            int nameIdx = -1;
            Tok last = u.t(b);
            boolean typeBefore = false;
            for (int i = a; i < b; i++) {
                Tok x = u.t(i);
                if (x.ident() && !x.is("const") && !x.is("volatile") && !x.is("struct") && !x.is("enum")
                        && !x.is("class") && !x.is("union")) typeBefore = true;
            }
            if (last.ident() && !PRIM_WORDS.contains(last.text()) && typeBefore && !u.t(u.prevSig(b)).is("::")) nameIdx = b;
            TypeInfo ti = tr.resolver.typeInfo(u, a, b, nameIdx);
            if (ti.unsupported() != null || ti.funcPtr() || ti.base().isEmpty()) return null;
            Map<String, Object> m = type(ti.base(), ti.ptr(), ti.constBase(), false);
            m.put("name", nameIdx >= 0 ? last.text() : "arg" + params.size());
            m.put("ref", ti.ref());
            params.add(reorder(m, "name"));
        }
        boolean isVoid = ret.base().equals("void") && ret.ptr() == 0;
        return map("name", typedefName, "result", isVoid ? null : type(ret.base(), ret.ptr(), ret.constBase(), false),
                "params", params);
    }

    /**
     * The element count of an array parameter, -1 if unknown, null if it is not an array: declared T a[N] (N
     * evaluated) or T a[], or named by --array-params (ArrayParams: a number or a #define; nothing else is an array).
     */
    private Long arraySize(Fn f, Param p, List<int[]> dims) {
        if (dims.size() > 1) return null;                         // T a[N][M]: a pointer to arrays
        if (dims.size() == 1) {
            List<Tok> expr = ConstEval.sigToks(f.u, dims.get(0)[0] + 1, dims.get(0)[1] - 1);
            Long v = expr.isEmpty() ? null : tr.evaluate(expr, Map.of());
            return v == null ? -1L : v;
        }
        ArrayParams.Entry entry = tr.arrays.entry(p);                 // only a parameter --array-params names
        if (entry == null) return null;
        String given = entry.size();
        if (given.isEmpty()) return -1L;
        if (given.matches("\\d+")) return Long.parseLong(given);
        Long v = defines.get(given);
        if (v == null) tr.warn(f.u, f.first, f.name + "." + p.name + ": array size '" + given + "' is not a number or #define");
        return v == null ? -1L : v;
    }

    private Map<String, Object> type(String base, int ptr, boolean constPointee, boolean fn) {
        return map("type", base, "ptr", ptr, "const", constPointee, "char", isChar(base), "fn", fn);
    }

    /** char, or a typedef of it (MATLAB's char_T): a char array or const char * is a Java String. */
    private boolean isChar(String base) {
        String b = base;
        for (int i = 0; i < 16; i++) {
            TypedefDef td = tr.typedefs.get(b);
            TypeInfo ti = td == null ? null : target(td);
            if (ti == null || ti.ptr() != 0 || ti.funcPtr()) break;
            for (int k = td.typeFrom; k <= td.typeTo; k++) if (td.u.t(k).is("[")) return false;   // typedef char s[8]
            b = ti.base();
        }
        return b.equals("char");
    }

    /** What a typedef stands for, or null if C cannot take it. */
    private TypeInfo target(TypedefDef td) {
        if (td.unsupported != null) return null;
        return td.using ? tr.resolver.typeInfo(td.u, td.typeFrom, td.typeTo, -1)
                : tr.resolver.typeInfo(td.u, td.typeFrom, td.typeTo, td.nameIdx);
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** The same map with {@code first} first (for reading). */
    private static Map<String, Object> reorder(Map<String, Object> m, String first) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put(first, m.get(first));
        r.putAll(m);
        return r;
    }
}
