package pli.runtime;

import java.math.BigDecimal;

/** ADDR, pointer arithmetic (POINTERADD, POINTERDIFF, p + n) and pointer values (BINARYVALUE, POINTERVALUE). */
public final class Ptrs {
    private Ptrs() {}

    /** ADDR of a scalar or a whole array: its storage, as element 0 */
    public static Object addr(Object storage, int elemBytes) { return new Ptr(storage, 0, elemBytes, 0); }

    /** ADDR of a scalar or whole array whose byte layout is known */
    public static Object addrL(Object storage, int elemBytes, String layout) { return new Ptr(storage, 0, elemBytes, 0, layout); }

    /** ADDR of a CHAR(*) parameter: its byte layout from the length of its value (kind C, V or Z) */
    public static Object addrStar(Object cell, String kind) {
        String s = ((String[]) cell)[0];
        int n = s == null ? 0 : s.length();
        String item = kind + n;
        return new Ptr(cell, 0, PFile.size(item), 0, item);
    }

    /** ADDR of an array element, with the array's byte layout */
    public static Object elemL(Object a, int i, int elemBytes, String layout) { return new Ptr(a, i, elemBytes, 0, layout); }

    /** a structure seen as an allocation, with its byte layout */
    public static Rec viewL(Object[] members, String name, String layout) {
        Rec r = view(members, name);
        r.layout = layout;
        return r;
    }

    /** ALLOCATE: the byte layout of the new allocation */
    public static Rec layout(Rec r, String layout) {
        r.layout = layout;
        return r;
    }

    /** ADDR of an array element: element i (row-major) of a */
    public static Object elem(Object a, int i, int elemBytes) { return new Ptr(a, i, elemBytes, 0); }

    /** a structure (not BASED) seen as an allocation: its members' storage; ADDR(S) and structure arguments */
    public static Rec view(Object[] members, String name) {
        Rec r = new Rec(members.length, name);
        System.arraycopy(members, 0, r.m, 0, members.length);
        r.view = true;
        return r;
    }

    /** ADDR of element subs of an array of structures whose members are in r (with dims outer dimensions) */
    public static Object structElem(Rec r, long[] subs, int elemBytes) {
        PArr a = (PArr) r.m[0];
        int idx = 0, n = 1;
        for (int k = 0; k < subs.length; k++) {
            long x = subs[k] - a.lo[k];
            if (x < 0 || x >= a.ext[k])
                throw RT.signal("SUBSCRIPTRANGE", "subscript " + subs[k] + " out of range in ADDR of " + r.name);
            idx = idx * a.ext[k] + (int) x;
            n *= a.ext[k];
        }
        return new Ptr(r, idx, elemBytes, n);
    }

    static Ptr asPtr(Object p, String what) {
        if (p == null) throw RT.signal("ERROR", what + ": the pointer is NULL");
        if (p instanceof Ptr) return (Ptr) p;
        return new Ptr(p, 0, 1, 0);
    }

    /** p + n bytes */
    public static Object add(Object p, long n) {
        Ptr x = asPtr(p, "pointer arithmetic");
        String lay = x.layout != null ? x.layout : x.base instanceof Rec ? ((Rec) x.base).layout : null;
        if (n % x.size != 0) {
            // not a whole number of elements: a byte address, used through a BASED variable that overlays the bytes
            if (lay == null || x.count > 0)
                throw RT.signal("ERROR", "pointer arithmetic: " + n + " bytes is not a whole number of " + x.size + "-byte elements"
                        + " of the storage the pointer refers to");
            return new Ptr(x.base, x.offset() + n, 1, 0, lay);
        }
        return new Ptr(x.base, x.index + n / x.size, x.size, x.count, x.layout);
    }

    /** p - q in bytes: both must point into the same storage */
    public static long diff(Object p, Object q) {
        Ptr x = asPtr(p, "POINTERDIFF"), y = asPtr(q, "POINTERDIFF");
        if (!sameBase(x.base, y.base))
            throw RT.signal("ERROR", "POINTERDIFF: the pointers refer to different variables or allocations");
        return x.offset() - y.offset();
    }

    static boolean sameBase(Object a, Object b) {
        if (a == b) return true;
        if (a instanceof Rec && b instanceof Rec && ((Rec) a).view && ((Rec) b).view) {
            Object[] x = ((Rec) a).m, y = ((Rec) b).m;
            if (x.length != y.length) return false;
            for (int i = 0; i < x.length; i++) if (x[i] != y[i]) return false;
            return true;
        }
        return false;
    }

    /** pointer comparison: 0 if both refer to the same storage */
    public static int cmp(Object a, Object b) {
        if (a == b) return 0;
        if (a == null || b == null) return 1;
        Ptr x = asPtr(a, ""), y = asPtr(b, "");
        return sameBase(x.base, y.base) && x.offset() == y.offset() ? 0 : 1;
    }

    // ------------------------------------------------------------- pointer values

    private static final java.util.List<Object> BASES = new java.util.ArrayList<>(java.util.List.of(new Object()));
    private static final java.util.Map<Object, Integer> IDS = new java.util.IdentityHashMap<>();
    private static final java.util.Map<Integer, Integer> SIZES = new java.util.HashMap<>();
    private static final java.util.Map<Integer, String> LAYOUTS = new java.util.HashMap<>();

    /** BINARYVALUE(p) and UNSPEC(p): a number that POINTERVALUE turns back into the pointer; NULL is 0 */
    public static synchronized long value(Object p) {
        if (p == null) return 0;
        Ptr x = asPtr(p, "");
        Integer id = IDS.get(x.base);
        if (id == null) {
            for (java.util.Map.Entry<Object, Integer> e : IDS.entrySet())
                if (sameBase(e.getKey(), x.base)) id = e.getValue();
        }
        if (id == null) {
            id = BASES.size();
            BASES.add(x.base);
            IDS.put(x.base, id);
            SIZES.put(id, x.size);
            if (x.layout != null) LAYOUTS.put(id, x.layout);
        }
        return ((long) id << 32) + x.offset();
    }

    public static synchronized Object pointerValue(long v) {
        if (v == 0) return null;
        int id = (int) (v >>> 32);
        long off = v & 0xFFFFFFFFL;
        if (id <= 0 || id >= BASES.size()) throw RT.signal("ERROR", "POINTERVALUE(" + v + ") is not the value of a pointer");
        Object base = BASES.get(id);
        int size = SIZES.getOrDefault(id, 1);
        if (off == 0 && base instanceof Rec && !((Rec) base).view) return base;
        if (off % size != 0) return new Ptr(base, off, 1, 0, LAYOUTS.get(id));
        return new Ptr(base, off / size, size, 0, LAYOUTS.get(id));
    }

    // ------------------------------------------------------------- dereference

    /** a pointer to element i of a's storage: the Java array holding it (of class c) */
    static Object backing(PArr a, Class<?> c) {
        if (c == long[].class) return a.l;
        if (c == double[].class) return a.d;
        if (c == BigDecimal[].class) return a.b;
        if (c == Object[].class) return a.o;
        return a.s;
    }

    /**
     * For a based scalar located by p (member idx of its allocation, storage class c): the Java array
     * that holds it; memberIdx gives its index in that array.
     */
    public static Object memberArr(Object p, int idx, Class<?> c, String var) {
        if (!(p instanceof Ptr)) return RT.member(p, idx, c, var);
        Ptr x = (Ptr) p;
        Object b = x.base;
        Object o;
        if (b instanceof Rec) {
            if (x.count > 0) {
                Object m = RT.member(b, idx, PArr.class, var);
                o = backing((PArr) m, c);
                if (o == null) throw RT.signal("ERROR", "pointer used for " + var + " refers to an element of a different type");
            } else {
                o = RT.member(b, idx, c, var);
            }
        } else if (b instanceof PArr) {
            if (idx != 0) throw RT.signal("ERROR", "pointer used for " + var + " refers to an array, not to a structure");
            o = backing((PArr) b, c);
            if (o == null) throw RT.signal("ERROR", "pointer used for " + var + " refers to an array of a different type");
        } else {
            o = RT.member(b, idx, c, var);
        }
        if (!c.isInstance(o)) throw RT.signal("ERROR", "pointer used for " + var + " refers to storage of a different type");
        long i = memberIdx(p, idx);
        if (i < 0 || i >= java.lang.reflect.Array.getLength(o))
            throw RT.signal("ERROR", "pointer used for " + var + " refers outside the storage of the variable it was made from");
        return o;
    }

    /** memberArr for a based variable whose layout d is known: an overlay of the bytes when it does not match */
    public static Object memberArrV(Object p, int idx, Class<?> c, String var, String d) {
        if (Views.needed(p, d)) return Views.make(p, idx, c, var, d);
        return memberArr(p, idx, c, var);
    }

    public static int memberIdxV(Object p, int idx, String d) {
        if (Views.needed(p, d)) return 0;
        return memberIdx(p, idx);
    }

    /** RT.member for a based variable whose layout d is known */
    public static Object memberV(Object p, int idx, Class<?> c, String var, String d) {
        if (p == null) throw RT.signal("ERROR", "reference to " + var + " through a NULL pointer");
        if (Views.needed(p, d)) return Views.make(p, idx, c, var, d);
        return RT.member(p, idx, c, var);
    }

    public static int memberIdx(Object p, int idx) {
        if (!(p instanceof Ptr)) return 0;
        Ptr x = (Ptr) p;
        if (x.base instanceof Rec && x.count > 0) {
            PArr m = (PArr) ((Rec) x.base).m[idx];
            return (int) (x.index * (m.size / x.count));
        }
        return (int) x.index;
    }

    /** the storage (cell or PArr) a based variable's member refers to, for uses other than a scalar's value */
    static Object deref(Ptr x, int idx, Class<?> c, String var) {
        Object b = x.base;
        if (x.index == 0 && x.count == 0) return RT.member(b, idx, c, var);
        if (c == PArr.class && b instanceof Rec && x.count > 0) {
            PArr m = (PArr) RT.member(b, idx, PArr.class, var);
            if (x.count == 1) return m;
        }
        throw RT.signal("ERROR", "pointer used for " + var + " refers to an element of an array: only scalars can be used"
                + " through it in this way (assign the value to a variable first)");
    }
}
