package io.nativeffm.recordgen;

import io.nativeffm.recordgen.Types.CallbackInfo;
import io.nativeffm.recordgen.Types.CbParam;
import io.nativeffm.recordgen.Types.CbResult;
import io.nativeffm.recordgen.Types.EnumInfo;
import io.nativeffm.recordgen.Types.HandleInfo;
import io.nativeffm.recordgen.Types.StructInfo;

import java.lang.foreign.MemorySegment;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.*;

/**
 * The API classes: one per Java class the model names (the functions and constants of one or more headers). Each
 * wrapper function becomes a method that looks like the provider's function: how a parameter is passed follows from
 * its C type (ParamKind), and failures go to the SafeWrapper's error handler.
 */
final class Api {

    /** How a parameter is passed. */
    enum ParamKind {
        PASS,              // int, double, other pointers (MemorySegment), function pointers
        ENUM,              // a Java enum, passed as its value
        STRUCT_PTR,        // S * : S (input) and an overload with Ref<S> (in/out)
        STRUCT_CONST_PTR,  // const S * (and S passed by value in C++): S, input only
        STRUCT_ARRAY,      // S a[N]: NativeArray<S>, passed as is
        STRING,            // const char *: String
        PRIM_REF,          // int *: Ref<Integer>, in/out
        PTR_REF,           // void **: Ref<MemorySegment>, in/out
        PRIM_ARRAY,        // double y[3]: double[], copied in (and back unless const)
        HANDLE,            // Engine * (an opaque type): Engine, its address
        HANDLE_REF,        // Engine **: Ref<Engine>, in/out
        CALLBACK           // void (*cb)(int): a Java interface (an upcall stub for the call), or a NativeCallback
    }

    enum RetKind { VOID, PASS, ENUM, STRUCT_VALUE, STRUCT_PTR, STRING, HANDLE }

    /** minSize: the array's element count (-1 if unknown); reference: never NULL (a C++ reference, a value). */
    record ApiParam(String javaName, Class<?> javaType, ParamKind kind, StructInfo struct, EnumInfo enumInfo,
                    long minSize, Jextract.Cell cell, boolean reference, boolean readOnly, HandleInfo handle,
                    CallbackInfo callback) {}

    /** cName: the wrapper function; provider: the function it calls, for error reports; resultCell: the result's layout. */
    record ApiFunction(String cName, String javaName, String prototype, Class<?> declaring, String method, RetKind ret,
                       Class<?> retType, StructInfo retStruct, EnumInfo retEnum, List<ApiParam> params, String provider,
                       String resultCell, HandleInfo retHandle, boolean retReference) {}

    /** A Java API class: functions and #define constants, of one or more headers. */
    record Facade(String name, List<ApiFunction> functions, Map<String, Long> constants, List<String> headers) {}

    private final Types types;
    private final Jextract jx;
    private final List<String> warnings;
    private final String prefix;

    Api(Types types, Jextract jx, String prefix, List<String> warnings) {
        this.types = types;
        this.jx = jx;
        this.prefix = prefix;
        this.warnings = warnings;
    }

    /** One class per Java class name of the model's headers, in header order; classes with nothing are left out. */
    List<Facade> facades(Model model) {
        Map<String, ApiFunction> byName = new LinkedHashMap<>();
        for (Model.Function f : model.functions()) {
            ApiFunction fn = function(f);
            if (fn != null) byName.put(f.safe(), fn);
        }
        Map<String, Facade> byClass = new LinkedHashMap<>();
        Set<String> claimed = new HashSet<>();
        for (Model.Header h : model.headers()) {
            Facade fa = byClass.computeIfAbsent(h.javaClass(), n -> new Facade(n, new ArrayList<>(), new LinkedHashMap<>(),
                    new ArrayList<>()));
            fa.headers().add(h.file());
            for (String f : h.functions()) {
                ApiFunction fn = byName.get(f);
                if (fn != null && claimed.add(f)) fa.functions().add(fn);
            }
            h.constants().forEach(fa.constants()::putIfAbsent);
        }
        List<Facade> facades = new ArrayList<>();
        for (Facade fa : byClass.values()) {
            if (fa.functions().isEmpty() && fa.constants().isEmpty()) continue;   // a header with types only
            Set<String> seen = new HashSet<>();
            for (ApiFunction fn : fa.functions()) {
                if (!seen.add(fn.javaName())) throw new GenException(fa.name() + ": two functions map to " + fn.javaName());
            }
            facades.add(fa);
        }
        return facades;
    }

    /**
     * The callback of a function pointer parameter: the typedef's (shared), or one for this parameter. Null, and
     * the parameter stays a MemorySegment, if jextract has no class for it.
     */
    private CallbackInfo callback(Model.Function f, Model.Param p) {
        Model.Signature sig = p.sig();
        if (sig.name() != null && types.callbacks.containsKey(sig.name())) return types.callbacks.get(sig.name());
        Jextract.FnPtr fp = sig.name() != null && jx.fnPtrs.containsKey(sig.name()) ? jx.fnPtrs.get(sig.name())
                : jx.fnPtrs.get(f.safe() + "$" + p.name());
        if (fp == null || fp.params().size() != sig.params().size()) {
            warnings.add(f.safe() + "." + p.name() + ": no jextract class for the callback, kept as MemorySegment");
            return null;
        }
        CallbackInfo cb = new CallbackInfo();
        cb.fnPtr = fp;
        String method = Types.memberName(f.safe().substring(prefix.length()));
        if (sig.name() != null) {
            cb.javaName = Types.typeName(sig.name());
            cb.helper = "of" + cb.javaName;
        } else {
            cb.javaName = Types.camel(method, true) + Types.camel(Types.memberName(p.name()), true);
            cb.owner = "";                                          // the API class: set when the facades are known
            cb.helper = "of" + cb.javaName;
        }
        StringJoiner c = new StringJoiner(", ");
        Set<String> names = new HashSet<>();
        for (int i = 0; i < sig.params().size(); i++) {
            Model.SigParam sp = sig.params().get(i);
            String n = Types.memberName(sp.name());
            while (!names.add(n)) n += "_";
            cb.params.add(cbParam(cb, n, sp, fp.params().get(i)));
            c.add(cDecl(sp.type(), sp.ref()) + " " + sp.name());
        }
        cb.result = sig.result() == null ? null : cbResult(cb, sig.result(), fp.result());
        String r = sig.result() == null ? "void" : cDecl(sig.result(), false);
        cb.cDecl = sig.name() != null ? "typedef " + r + " (*" + sig.name() + ")(" + c + ")" : r + " (*" + p.name() + ")(" + c + ")";
        if (sig.name() != null) types.callbacks.put(sig.name(), cb);
        types.allCallbacks.add(cb);
        return cb;
    }

    /** A callback parameter's Java type: as for an API parameter, read-only (C++ gets nothing back). */
    private CbParam cbParam(CallbackInfo cb, String n, Model.SigParam sp, Class<?> carrier) {
        Model.Type t = sp.type();
        String decl = cDecl(t, sp.ref()) + " " + sp.name();
        if (carrier.isPrimitive()) {
            if (carrier == int.class && t.ptr() == 0 && types.enums.containsKey(t.name())) {
                EnumInfo e = types.enums.get(t.name());
                cb.enums.add(e);
                return new CbParam(n, e.javaName, e.javaName + ".ofOrNull(%s)", decl, "{@code null} for a value " + e.javaName + " has no constant for");
            }
            return new CbParam(n, carrier.getName(), "%s", decl, null);
        }
        if (t.ptr() == 1 && types.handles.containsKey(t.name())) {
            HandleInfo h = types.handles.get(t.name());
            return new CbParam(n, h.javaName, h.javaName + ".of(%s)", decl, sp.ref() ? null : "{@code null} for {@code NULL}");
        }
        StructInfo st = types.struct(t.name());
        if (st != null && (t.ptr() == 0 || t.ptr() == 1 && t.isConst())) {
            cb.structs.add(st);
            return t.ptr() == 0 ? new CbParam(n, st.ref(), st.ref() + ".from(%s)", decl, "a copy")
                    : new CbParam(n, st.ref(), st.ref() + ".fromPointer(%s)", decl,
                    "a copy" + (sp.ref() ? "" : "; {@code null} for {@code NULL}"));
        }
        if (t.ptr() == 1 && t.isChar() && t.isConst()) {
            return new CbParam(n, "String", "RecordSupport.readCString(%s)", decl, "a copy; {@code null} for {@code NULL}");
        }
        return new CbParam(n, "MemorySegment", "%s", decl, st != null
                ? "the struct itself (" + st.ref() + ".from / writeTo to read or change it)" : null);
    }

    private CbResult cbResult(CallbackInfo cb, Model.Type t, Class<?> carrier) {
        if (carrier.isPrimitive()) {
            if (carrier == int.class && t.ptr() == 0 && types.enums.containsKey(t.name())) {
                EnumInfo e = types.enums.get(t.name());
                cb.enums.add(e);
                return new CbResult(e.javaName, "RecordSupport.enumValue(%s)", "0");
            }
            String zero = switch (carrier.getName()) {
                case "boolean" -> "false";
                case "long" -> "0L";
                case "float" -> "0f";
                case "double" -> "0.0";
                case "char" -> "'\\0'";
                case "byte" -> "(byte) 0";
                case "short" -> "(short) 0";
                default -> "0";
            };
            return new CbResult(carrier.getName(), "%s", zero);
        }
        if (t.ptr() == 1 && types.handles.containsKey(t.name())) {
            return new CbResult(types.handles.get(t.name()).javaName, "NativeHandle.addressOf(%s)", "MemorySegment.NULL");
        }
        return new CbResult("MemorySegment", "RecordSupport.orNull(%s)", "MemorySegment.NULL");
    }

    private static String cDecl(Model.Type t, boolean ref) {
        String base = (t.isConst() && t.ptr() > 0 ? "const " : "") + t.name();
        return t.ptr() == 0 ? base : base + (ref ? "*".repeat(t.ptr() - 1) + "&" : "*".repeat(t.ptr()));
    }

    /** A wrapper function "int safe_F(<F's parameters>, R *result)" as a Java method F(<parameters>) returning R. */
    private ApiFunction function(Model.Function f) {
        int count = f.params().size() + (f.result() != null ? 1 : 0);
        Method m = jx.method(f.safe(), count);
        if (m == null) {                                // under an #if that is false for jextract: it did not see it
            if (f.condition() == null) {
                boolean longDouble = f.decl().matches("(?s).*\\blong\\s+double\\b.*");
                warnings.add(f.provider() + ": not in jextract's output (" + (longDouble ? "it uses long double, which Java"
                        + " has no type for" : "a type jextract does not support: see its warnings") + "), skipped");
            }
            return null;
        }
        Class<?> declaring = m.getDeclaringClass();
        Class<?>[] javaTypes = m.getParameterTypes();
        Parameter[] reflected = m.getParameters();
        List<ApiParam> params = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < f.params().size(); i++) {
            Model.Param p = f.params().get(i);
            Model.Type ct = p.type();
            Class<?> jt = javaTypes[i];
            String name = Types.memberName(reflected[i].isNamePresent() ? reflected[i].getName() : p.name());
            while (!names.add(name)) name += "_";
            long arraySize = p.array() == null ? -2 : p.array();            // -2: not an array
            ParamKind kind = ParamKind.PASS;
            StructInfo st = null;
            EnumInfo en = null;
            Jextract.Cell cell = null;
            boolean readOnly = false;
            HandleInfo handle = null;
            CallbackInfo callback = p.sig() != null && jt == MemorySegment.class ? callback(f, p) : null;
            if (callback != null) {
                kind = ParamKind.CALLBACK;
            } else if (jt == int.class && ct.ptr() == 0 && types.enums.containsKey(ct.name())) {
                kind = ParamKind.ENUM;
                en = types.enums.get(ct.name());
            } else if (!jt.isPrimitive() && !ct.fn()) {
                StructInfo target = types.struct(ct.name());
                if (arraySize != -2 && target == null && types.handles.containsKey(ct.name())) {
                    // CppToC rejects arrays of types it knows to be opaque; this one became a handle here
                    warnings.add(f.provider() + "." + p.name() + ": an array of " + ct.name() + ", which Java sees only"
                            + " as a handle (" + types.handles.get(ct.name()).reason + "): passed as a MemorySegment");
                }
                if ((ct.ptr() == 1 || ct.ptr() == 2) && arraySize == -2 && types.handles.containsKey(ct.name())) {
                    kind = ct.ptr() == 1 ? ParamKind.HANDLE : ParamKind.HANDLE_REF;   // Engine *, Engine **
                    handle = types.handles.get(ct.name());
                } else if (ct.ptr() == 1 && target != null) {
                    kind = arraySize != -2 ? ParamKind.STRUCT_ARRAY : ct.isConst() ? ParamKind.STRUCT_CONST_PTR : ParamKind.STRUCT_PTR;
                    st = target;
                } else if (ct.ptr() == 1 && ct.isChar() && ct.isConst()) {
                    kind = ParamKind.STRING;
                } else if (ct.ptr() == 1 && arraySize != -2 && (cell = jx.primitive(ct.name(), declaring)) != null) {
                    kind = ParamKind.PRIM_ARRAY;                            // double y[3] -> double[]
                    readOnly = ct.isConst();
                } else if (ct.ptr() == 1 && !ct.isConst() && arraySize == -2 && (cell = jx.primitive(ct.name(), declaring)) != null) {
                    kind = ParamKind.PRIM_REF;                              // int *count -> Ref<Integer>
                } else if (ct.ptr() == 2 && ct.name().equals("void")) {
                    kind = ParamKind.PTR_REF;                               // void **out -> Ref<MemorySegment>
                }
            }
            // a C++ reference, or a struct passed by value (a const pointer in the safe wrapper API): never null
            boolean reference = p.ref() || p.byValue() && kind == ParamKind.STRUCT_CONST_PTR;
            params.add(new ApiParam(name, jt, kind, st, en, arraySize, cell, reference, readOnly, handle, callback));
        }

        RetKind rk;
        StructInfo rs = null;
        EnumInfo re = null;
        HandleInfo rh = null;
        String resultCell = null;
        Class<?> retClass;
        Model.Type ret = f.result();
        if (ret == null) {
            rk = RetKind.VOID;
            retClass = void.class;
        } else if (ret.ptr() == 0 && types.enums.containsKey(ret.name())) {
            rk = RetKind.ENUM;
            re = types.enums.get(ret.name());
            resultCell = "ValueLayout.JAVA_INT";
            retClass = int.class;
        } else if (ret.ptr() == 0 && types.struct(ret.name()) != null) {
            rk = RetKind.STRUCT_VALUE;
            rs = types.struct(ret.name());
            resultCell = rs.ref() + ".LAYOUT";
            retClass = m.getReturnType();
        } else if (ret.ptr() == 1 && types.handles.containsKey(ret.name())) {
            rk = RetKind.HANDLE;                                            // Engine *, Engine &
            rh = types.handles.get(ret.name());
            resultCell = "ValueLayout.ADDRESS";
            retClass = m.getReturnType();
        } else if (ret.ptr() == 1 && types.struct(ret.name()) != null) {
            rk = RetKind.STRUCT_PTR;                                        // T* or T& (never NULL)
            rs = types.struct(ret.name());
            resultCell = "ValueLayout.ADDRESS";
            retClass = m.getReturnType();
        } else if (ret.ptr() == 1 && ret.isChar() && ret.isConst()) {
            rk = RetKind.STRING;
            resultCell = "ValueLayout.ADDRESS";
            retClass = m.getReturnType();
        } else if (ret.ptr() == 0) {
            Jextract.Cell c = jx.primitive(ret.name(), declaring);
            if (c == null) {
                String declared = f.decl().substring(0, Math.max(0, f.decl().indexOf(f.provider() + "("))).strip();
                warnings.add(f.safe() + ": unsupported result type '" + declared.replaceAll("\\b\\w+::", "") + "', skipped");
                return null;
            }
            rk = RetKind.PASS;
            resultCell = c.layoutExpr();
            retClass = c.carrier();
        } else {
            rk = RetKind.PASS;                                              // other pointers: MemorySegment
            resultCell = "ValueLayout.ADDRESS";
            retClass = MemorySegment.class;
        }
        String javaName = Types.memberName(f.safe().substring(prefix.length()));
        boolean retReference = f.decl().matches("(?s).*&\\s*(?:\\w+::)*" + java.util.regex.Pattern.quote(f.provider()) + "\\s*\\(.*");
        return new ApiFunction(f.safe(), javaName, f.decl(), declaring, m.getName(), rk, retClass, rs, re, params,
                f.provider(), resultCell, rh, retReference);
    }
}
