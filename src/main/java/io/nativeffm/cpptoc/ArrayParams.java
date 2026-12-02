package io.nativeffm.cpptoc;

import io.nativeffm.cpptoc.Ast.Fn;
import io.nativeffm.cpptoc.Ast.Param;
import io.nativeffm.cpptoc.Ast.StructDef;
import io.nativeffm.cpptoc.Ast.TypeInfo;
import io.nativeffm.cpptoc.Ast.TypedefDef;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * --array-params (providerArrayParameters), checked against the functions the safe wrapper bridges: which pointer
 * parameters are arrays. A C++ declaration cannot say that {@code Orange *p} points to 500 oranges, so the user
 * says it; and only what the user names is an array (besides parameters declared {@code T a[N]} or {@code T a[]},
 * which the header itself declares as arrays). An entry is one of:
 * <ul>
 *   <li>{@code function.param}: that function's parameter; the function as declared, with or without its namespace
 *       ({@code fill.items}, {@code shop::fill.items}); every overload of it that has the parameter;</li>
 *   <li>{@code *.param}: the parameter of that name in every function that has one;</li>
 *   <li>{@code param}: the parameter of that name, if only one function has one. If several do, it is an error that
 *       names them: one function's single object must not become an array because another's array has its name.</li>
 * </ul>
 * Each may end in {@code =SIZE} (a number or a #define). An entry that names no parameter, or a parameter that
 * cannot be an array (passed by value, a reference, not a single pointer, a {@code const char *} string, a pointer
 * to a type Java cannot index: an opaque struct or class, a union, {@code void}), is an error too: a pointer Java
 * passes as one element while C reads many is memory corruption, and a silent typo makes one.
 */
final class ArrayParams {

    /** An entry as given: the function (null: none, "*": every one), the parameter, the size ("" if none). */
    record Entry(String text, String function, String param, String size) {}

    private final List<Entry> entries = new ArrayList<>();
    /** The listed parameters, and the entry that made each one an array. */
    private final Map<Param, Entry> listed = new IdentityHashMap<>();
    /** What each listed parameter is, for the log: "updateStore.oranges[CAP]", in the functions' order. */
    private final Map<Param, String> described = new LinkedHashMap<>();

    /** Adds an entry of --array-params ([function.]param[=size]). */
    void add(String spec) {
        String[] kv = spec.split("=", 2);
        String name = kv[0].strip(), size = kv.length == 2 ? kv[1].strip() : "";
        int dot = name.lastIndexOf('.');
        String fn = dot < 0 ? null : name.substring(0, dot).strip().replaceFirst("^::", "");
        String param = (dot < 0 ? name : name.substring(dot + 1)).strip();
        if (!param.matches("[A-Za-z_]\\w*") || fn != null && !fn.equals("*") && !fn.matches("[A-Za-z_]\\w*(::[A-Za-z_]\\w*)*")) {
            throw new Fail("--array-params: '" + spec + "' is not [function.]param[=size] (function: f, ns::f or *)");
        }
        if (!size.isEmpty() && !size.matches("\\d+|[A-Za-z_]\\w*")) {
            throw new Fail("--array-params: the size in '" + spec + "' is not a number or a #define name");
        }
        entries.add(new Entry(spec.strip(), fn, param, size));
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    /** Matches every entry against fns (the bridged functions); a Fail for an entry that is wrong. */
    void resolve(Translation tr, List<Fn> fns) {
        listed.clear();
        described.clear();
        for (Entry e : entries) {
            List<Fn> named = new ArrayList<>();                       // the functions that have the parameter
            for (Fn f : fns) {
                if (e.function() != null && !e.function().equals("*") && !e.function().equals(f.name)
                        && !e.function().equals(f.qualified().replaceFirst("^::", ""))) continue;
                if (f.params.stream().anyMatch(p -> e.param().equals(p.name))) named.add(f);
            }
            if (named.isEmpty()) throw new Fail(noMatch(e, fns));
            Set<String> distinct = new LinkedHashSet<>();
            for (Fn f : named) distinct.add(f.qualified().replaceFirst("^::", ""));
            if (e.function() == null && distinct.size() > 1) {
                throw new Fail("--array-params: '" + e.text() + "' names a parameter of " + distinct.size()
                        + " functions: " + String.join(", ", distinct) + ". Only the parameters you name are arrays,"
                        + " so name the function whose " + e.param() + " is an array (" + distinct.iterator().next()
                        + "." + e.text() + "), or write *." + e.text() + " if it is an array in every one of them");
            }
            for (Fn f : named) {
                for (Param p : f.params) {
                    if (!e.param().equals(p.name)) continue;
                    String why = f.u.t(p.typeTo).is("]") ? null : cannotBeArray(tr, p);   // T a[]: one already
                    if (why != null) {
                        throw new Fail("--array-params: '" + e.text() + "': " + f.qualified().replaceFirst("^::", "")
                                + "." + p.name + " is " + why + ", so it cannot be an array");
                    }
                    listed.putIfAbsent(p, e);
                }
            }
        }
        for (Fn f : fns) {
            for (Param p : f.params) {
                Entry e = listed.get(p);
                if (e != null) {
                    described.put(p, f.qualified().replaceFirst("^::", "") + "." + p.name
                            + "[" + (e.size().isEmpty() ? "" : e.size()) + "]");
                }
            }
        }
    }

    /** The entry that makes p an array, or null: p is not listed. */
    Entry entry(Param p) {
        return listed.get(p);
    }

    /** The listed parameters, as "function.param[SIZE]", in the order of the functions. */
    List<String> describe() {
        return List.copyOf(described.values());
    }

    /** Why parameter p cannot be an array (null: it can): only a single pointer to numbers or to a struct can. */
    private static String cannotBeArray(Translation tr, Param p) {
        if (p.byValueStruct) return "a struct passed by value";
        if (p.ref) return "a C++ reference";
        if (p.funcPtr) return "a function pointer";
        if (p.type == null) return "of a type C cannot take";
        if (p.type.ptr() == 0) return "not a pointer (" + p.type.base() + ")";
        if (p.type.ptr() > 1) return "a pointer to pointers (" + p.type.base() + " " + "*".repeat(p.type.ptr()) + ")";
        String base = resolved(tr, p.type.base());
        if (base.equals("void")) return "a void *, whose elements have no type";
        if (base.equals("char") && p.type.constBase()) return "a string (const char *)";
        StructDef s = tr.structs.get(base);
        if (s == null) s = tr.structs.get(p.type.base());
        if (s != null && s.isUnion) return "a pointer to a union, which Java cannot index";
        if (s != null && s.opaque != null) {
            return "a pointer to " + p.type.base() + ", which Java sees only as a handle (" + s.opaque + ")";
        }
        if (s == null && (tr.forwardStructs.contains(base) || tr.forwardStructs.contains(p.type.base()))) {
            return "a pointer to " + p.type.base() + ", a type that is only declared (struct " + p.type.base() + ";)"
                    + " and that Java sees only as a handle";
        }
        return null;
    }

    /** A type name through its typedefs (real_T: double), as far as plain names go. */
    private static String resolved(Translation tr, String base) {
        String b = base;
        for (int i = 0; i < 16; i++) {
            TypedefDef td = tr.typedefs.get(b);
            if (td == null || td.unsupported != null) break;
            TypeInfo ti = td.using ? tr.resolver.typeInfo(td.u, td.typeFrom, td.typeTo, -1)
                    : tr.resolver.typeInfo(td.u, td.typeFrom, td.typeTo, td.nameIdx);
            if (ti == null || ti.ptr() != 0 || ti.funcPtr() || ti.base().equals(b)) break;
            b = ti.base();
        }
        return b;
    }

    /** No function has the parameter: say which parameters there are, with the near names first. */
    private static String noMatch(Entry e, List<Fn> fns) {
        List<String> near = new ArrayList<>(), pointers = new ArrayList<>();
        boolean functionFound = false;
        for (Fn f : fns) {
            boolean thisFunction = e.function() != null && (e.function().equals(f.name)
                    || e.function().equals(f.qualified().replaceFirst("^::", "")));
            functionFound |= thisFunction;
            for (Param p : f.params) {
                if (p.type == null || p.type.ptr() == 0 || p.name == null) continue;
                String full = f.qualified().replaceFirst("^::", "") + "." + p.name;
                if (distance(p.name, e.param()) <= 2) near.add(full);
                else if (thisFunction || e.function() == null) pointers.add(full);
            }
        }
        String where = e.function() == null || e.function().equals("*") ? "no function bridged to Java has a parameter "
                + e.param() : functionFound ? e.function() + " has no parameter " + e.param()
                : "no function bridged to Java is named " + e.function();
        List<String> hints = new ArrayList<>(near);
        for (String x : pointers) if (hints.size() < 12) hints.add(x);
        return "--array-params: '" + e.text() + "': " + where + (hints.isEmpty() ? ""
                : ". Pointer parameters" + (near.isEmpty() ? "" : " (the near names first)") + ": " + String.join(", ", hints))
                + ". An entry that names nothing would leave the array it meant passed as one element";
    }

    private static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + (Character.toLowerCase(a.charAt(i - 1)) == Character.toLowerCase(b.charAt(j - 1)) ? 0 : 1));
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }
}
