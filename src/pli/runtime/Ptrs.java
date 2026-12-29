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

    /*
     * A pointer's value as a number (BINARYVALUE, UNSPEC, and a pointer stored in bytes): each storage a
     * pointer refers to is given a range of addresses of its own, the first time one of its pointers is
     * turned into a number, so that numbers keep the distances between pointers into the same storage
     * and POINTERVALUE turns a number back into the pointer. Addresses are below 2**31, so they fit the
     * 4 bytes of a 31-bit pointer; NULL is 0.
     */

    /**
     * A range of addresses: a storage's bytes from off on, len of them. Storage from ALLOCATE is held
     * until it is freed; a variable's storage is held weakly, so that its addresses do not keep it.
     */
    private static final class Region {
        final long start, off, len;
        final int size, count;
        final String layout;
        /** storage from ALLOCATE (not a view); else null */
        final Rec alloc;
        /** the storage, or for a view of a structure its first member (see key) */
        final Key ref;
        /** a view of a structure: its members (weak references), its name and its layout */
        final Object[] members;
        final String name, recLayout;

        Region(long start, Object base, long off, long len, int size, int count, String layout) {
            this.start = start;
            this.off = off;
            this.len = len;
            this.size = size;
            this.count = count;
            this.layout = layout;
            Rec r = base instanceof Rec ? (Rec) base : null;
            alloc = r != null && !r.view ? r : null;
            ref = new Key(key(base), start);
            if (r != null && r.view) {
                members = new Object[r.m.length];
                for (int i = 0; i < r.m.length; i++) members[i] = new java.lang.ref.WeakReference<>(r.m[i]);
                name = r.name;
                recLayout = r.layout;
            } else {
                members = null;
                name = recLayout = null;
            }
        }

        /** the storage, or null if it is gone */
        Object base() {
            if (alloc != null) return alloc;
            if (members == null) return ref.get();
            Object[] m = new Object[members.length];
            for (int i = 0; i < m.length; i++)
                if ((m[i] = ((java.lang.ref.WeakReference<?>) members[i]).get()) == null) return null;
            Rec v = view(m, name);
            v.layout = recLayout;
            return v;
        }
    }

    /** a weak reference to a storage, which knows the region it is for */
    private static final class Key extends java.lang.ref.WeakReference<Object> {
        final long start;

        Key(Object o, long start) {
            super(o, QUEUE);
            this.start = start;
        }
    }

    private static final java.lang.ref.ReferenceQueue<Object> QUEUE = new java.lang.ref.ReferenceQueue<>();
    private static final java.util.TreeMap<Long, Region> BY_ADDR = new java.util.TreeMap<>();
    /** the regions of each storage, by the object that identifies it (see key); none of those defines equals */
    private static final java.util.Map<Object, java.util.List<Region>> BY_BASE = new java.util.WeakHashMap<>();
    /** the first address given; the next free one */
    private static final long FIRST = 0x10000;
    private static long next = FIRST;
    private static final long LIMIT = 0x7FFF0000L;

    /** what identifies the storage of base: a view of a structure is made anew by each ADDR, its first member is not */
    private static Object key(Object base) {
        if (base instanceof Rec && ((Rec) base).view && ((Rec) base).m.length > 0) return ((Rec) base).m[0];
        return base;
    }

    /** the regions of storage that is gone: their addresses lead nowhere */
    private static void expunge() {
        java.lang.ref.Reference<?> r;
        while ((r = QUEUE.poll()) != null) BY_ADDR.remove(((Key) r).start);
    }

    /** the bytes the storage x refers to takes, or -1 if that is not known */
    private static long extent(Ptr x) {
        Object b = x.base;
        if (b instanceof Rec) {
            Rec r = (Rec) b;
            if (!r.view && r.bytes > 0) return r.bytes;
            String lay = r.layout != null ? r.layout : x.layout;
            long n = lay == null ? -1 : PFile.layoutBytes(r.m, lay);
            if (n >= 0) return n;
            return r.view || x.count > 0 ? -1 : r.bytes;
        }
        if (x.count > 0) return (long) x.size * x.count;
        if (b instanceof PArr) return (long) x.size * ((PArr) b).size;
        if (x.layout != null) {
            long n = PFile.layoutBytes(new Object[] {b}, x.layout);
            if (n >= 0) return n;
        }
        return x.size;
    }

    /** BINARYVALUE(p), UNSPEC(p) and p stored in bytes: its address; NULL is 0 */
    public static synchronized long value(Object p) {
        if (p == null) return 0;
        Ptr x = p instanceof Ptr ? (Ptr) p : new Ptr(p, 0, 1, 0);
        if (x.base == Ptr.WILD) return x.offset();
        long off = x.offset();
        Object k = key(x.base);
        java.util.List<Region> rs = BY_BASE.get(k);
        expunge();
        if (rs != null) {
            for (Region r : rs)
                if (sameBase(r.base(), x.base) && off >= r.off && off <= r.off + r.len) return r.start + off - r.off;
        }
        // a new range: all of the storage, or (if the pointer is past the range it has) from where the pointer is
        long len = extent(x);
        long from = 0;
        if (rs != null) for (Region r : rs) if (sameBase(r.base(), x.base)) from = off;
        if (len < 0 || from > 0) len = Math.max(len - from, 4096);
        len = Math.max(len, 1);
        long start = next;
        if (start + len >= LIMIT) throw RT.signal("STORAGE", "no more addresses for pointers stored as numbers");
        next = (start + len + 16 + 15) & ~15L; // room for the pointer just past the end, then on a 16-byte boundary
        Region r = new Region(start, x.base, from, len, x.size, x.count, x.layout);
        BY_ADDR.put(start, r);
        BY_BASE.computeIfAbsent(k, z -> new java.util.ArrayList<>()).add(r);
        return start + off - from;
    }

    /** the pointer whose address is v, or null if v is no pointer's (0 is NULL) */
    static synchronized Object find(long v) {
        java.util.Map.Entry<Long, Region> e = BY_ADDR.floorEntry(v);
        if (e == null) return null;
        Region r = e.getValue();
        long off = r.off + v - r.start;
        if (v - r.start > r.len) return null;
        Object base = r.base();
        if (base == null) return null;
        if (off == 0 && base instanceof Rec && !((Rec) base).view) return base;
        if (off % r.size != 0) return new Ptr(base, off, 1, 0, r.layout);
        return new Ptr(base, off / r.size, r.size, r.count, r.layout);
    }

    public static Object pointerValue(long v) {
        if (v == 0) return null;
        Object p = find(v);
        if (p == null) throw RT.signal("ERROR", "POINTERVALUE(" + v + ") is not the value of a pointer");
        return p;
    }

    /** a pointer read from bytes: the pointer with that address, or one that holds the address but cannot be used */
    static Object fromBytes(long v) {
        if (v == 0) return null;
        Object p = find(v);
        return p != null ? p : new Ptr(Ptr.WILD, v, 1, 0);
    }

    /** FREE: the storage's addresses are not used again, but no longer lead to it */
    static synchronized void forget(Rec r) {
        java.util.List<Region> rs = BY_BASE.remove(key(r));
        if (rs != null) for (Region x : rs) BY_ADDR.remove(x.start);
    }

    static RuntimeException wild(Ptr x, String var) {
        return RT.signal("ERROR", "pointer used for " + var + " holds the address " + x.offset() + ", read from bytes, which is"
                + " not the address of storage of this program");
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
        if (b == Ptr.WILD) throw wild(x, var);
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
        if (b == Ptr.WILD) throw wild(x, var);
        if (x.index == 0 && x.count == 0) return RT.member(b, idx, c, var);
        if (c == PArr.class && b instanceof Rec && x.count > 0) {
            PArr m = (PArr) RT.member(b, idx, PArr.class, var);
            if (x.count == 1) return m;
        }
        throw RT.signal("ERROR", "pointer used for " + var + " refers to an element of an array: only scalars can be used"
                + " through it in this way (assign the value to a variable first)");
    }
}
