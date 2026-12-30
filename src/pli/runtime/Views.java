package pli.runtime;

import java.math.BigDecimal;
import java.util.Map;

/**
 * BASED variables that overlay storage of another type or shape (byte-level overlays): a
 * CHAR(4) BASED variable over a FIXED BIN(31), a structure over a CHAR(80) buffer, an array
 * located by a pointer to an element of another array. The storage the pointer refers to is
 * laid out in bytes as record I/O lays it out (FIXED BINARY big-endian, FIXED DECIMAL packed,
 * characters one byte each, ...); the BASED item's bytes are decoded into a temporary of its own
 * type, and a store into the temporary is encoded back into those bytes.
 */
public final class Views {
    private Views() {}

    /** set once any overlay is made: until then, stores need not look for one */
    public static volatile boolean any;

    /** the overlays made by this thread, by the Java array that holds the temporary's values */
    private static final ThreadLocal<Map<Object, View>> VIEWS = ThreadLocal.withInitial(java.util.WeakHashMap::new);

    private static final class View {
        Object[] parts;
        String layout, item, var;
        int off, len;
        /** bytes of the storage the view covers, when a CHAR(n) overlay goes past its end; else len */
        int avail;
        Object temp;
        byte[] snap;
        /** IBM's mapping: the member's place in the structure, and the bit the structure starts at */
        Mapping.Leaf leaf;
        long baseBits;
    }

    /** the based variable's members, from the compiler's description */
    private static final class Desc {
        String[] items;
        int[] counts, kinds, offsets;
        int[][] shapes;
        String layout;
        /** IBM's mapping of the based structure, or null */
        Mapping mapping;
    }

    private static final Map<String, Desc> DESCS = new java.util.concurrent.ConcurrentHashMap<>();

    /** desc: for each elementary item, "item TAB count TAB kind TAB lo:hi;lo:hi", separated by newlines */
    private static Desc desc(String d) {
        return DESCS.computeIfAbsent(d, s -> {
            String mapped = null;
            int sep = s.indexOf('\u0001');
            if (sep >= 0) {
                mapped = s.substring(sep + 1);
                s = s.substring(0, sep);
            }
            String[] lines = s.split("\n");
            Desc x = new Desc();
            int n = lines.length;
            x.items = new String[n];
            x.counts = new int[n];
            x.kinds = new int[n];
            x.offsets = new int[n];
            x.shapes = new int[n][];
            StringBuilder lay = new StringBuilder();
            int off = 0;
            for (int i = 0; i < n; i++) {
                String[] f = lines[i].split("\t", -1);
                x.items[i] = f[0];
                x.counts[i] = Integer.parseInt(f[1]);
                x.kinds[i] = Integer.parseInt(f[2]);
                if (!f[3].isEmpty()) {
                    String[] ds = f[3].split(";");
                    x.shapes[i] = new int[ds.length * 2];
                    for (int k = 0; k < ds.length; k++) {
                        String[] lh = ds[k].split(":");
                        x.shapes[i][2 * k] = Integer.parseInt(lh[0]);
                        x.shapes[i][2 * k + 1] = Integer.parseInt(lh[1]);
                    }
                }
                x.offsets[i] = off;
                off += x.counts[i] * PFile.size(x.items[i]);
                if (i > 0) lay.append(',');
                lay.append(x.items[i]);
            }
            x.layout = lay.toString();
            if (mapped != null) {
                x.layout = mapped;
                x.mapping = Mapping.of(mapped);
            }
            return x;
        });
    }

    /** the description of a CHAR(n) or BIT(n) whose length n is known only when it is used */
    public static String lenDesc(String kind, long n, String rest) {
        return kind + Math.max(n, 0) + rest;
    }

    /** the storage a pointer refers to: {parts, layout, byte offset}, or null if its layout is not known */
    private static Object[] target(Object p) {
        if (p instanceof Ptr) {
            Ptr x = (Ptr) p;
            if (x.base instanceof Rec) {
                Rec r = (Rec) x.base;
                String lay = r.layout != null ? r.layout : x.layout;
                if (lay == null) return null;
                return new Object[] {r.m, lay, x.offset()};
            }
            if (x.layout == null) return null;
            return new Object[] {new Object[] {x.base}, x.layout, x.offset()};
        }
        if (p instanceof Rec && ((Rec) p).layout != null) return new Object[] {((Rec) p).m, ((Rec) p).layout, 0L};
        return null;
    }

    /** the storage p refers to, with its layout and offset; ERROR if there is none (for what, a built-in) */
    private static Object[] bytesTarget(Object p, long n, String what) {
        if (p == null) throw RT.signal("ERROR", what + ": the pointer is NULL");
        if (p instanceof Rec && ((Rec) p).freed) throw RT.signal("ERROR", what + ": the storage was freed");
        if (p instanceof Ptr && ((Ptr) p).base instanceof Rec && ((Rec) ((Ptr) p).base).freed)
            throw RT.signal("ERROR", what + ": the storage was freed");
        Object[] t = target(p);
        if (t == null)
            throw RT.signal("ERROR", what + ": the storage the pointer refers to has no byte layout here (it holds data"
                    + " such as pointers, or strings whose length is not fixed)");
        if (n < 0) throw RT.signal("ERROR", what + ": a negative number of bytes (" + n + ")");
        return t;
    }

    /** the n bytes at p (COMPARE, HEXIMAGE, PLIMOVE) */
    static byte[] read(Object p, long n, String what) {
        flushAll();
        Object[] t = bytesTarget(p, n, what);
        byte[] image = PFile.encode((Object[]) t[0], (String) t[1]);
        long off = (Long) t[2];
        if (off + n > image.length)
            throw RT.signal("ERROR", what + ": " + n + " bytes from the pointer go past the end of its storage ("
                    + (image.length - off) + " bytes)");
        return java.util.Arrays.copyOfRange(image, (int) off, (int) (off + n));
    }

    /** the bytes b stored at p (PLIMOVE, PLIFILL) */
    static void write(Object p, byte[] b, String what) {
        flushAll();
        Object[] t = bytesTarget(p, b.length, what);
        Object[] parts = (Object[]) t[0];
        String lay = (String) t[1];
        byte[] image = PFile.encode(parts, lay);
        long off = (Long) t[2];
        if (off + b.length > image.length)
            throw RT.signal("ERROR", what + ": " + b.length + " bytes from the pointer go past the end of its storage ("
                    + (image.length - off) + " bytes)");
        System.arraycopy(b, 0, image, (int) off, b.length);
        PFile.decode(image, parts, lay);
    }

    /** the n bytes at p (an SQLDA's LOB, for OPEN or EXECUTE USING DESCRIPTOR) */
    public static byte[] loadBytes(Object p, long n) {
        return read(p, n, "the storage SQLDATA points to");
    }

    /** the bytes b stored at p (an SQLDA's LOB, for FETCH USING DESCRIPTOR) */
    public static void storeBytes(Object p, byte[] b) {
        write(p, b, "the storage SQLDATA points to");
    }

    /**
     * Store v at p as a value of layout item (FETCH USING DESCRIPTOR): the bytes v has as such an item
     * replace those at p. v is a Long, Double, BigDecimal or String, converted to the item's type.
     */
    public static void storeAs(Object p, String item, Object v) {
        Object cell = cellFor(item);
        if (cell instanceof long[]) ((long[]) cell)[0] = v instanceof Number ? ((Number) v).longValue() : new BigDecimal(v.toString().trim()).longValue();
        else if (cell instanceof double[]) ((double[]) cell)[0] = v instanceof Number ? ((Number) v).doubleValue() : Double.parseDouble(v.toString().trim());
        else if (cell instanceof BigDecimal[]) ((BigDecimal[]) cell)[0] = v instanceof BigDecimal ? (BigDecimal) v
                : v instanceof Long ? BigDecimal.valueOf((Long) v) : v instanceof Double ? BigDecimal.valueOf((Double) v)
                : new BigDecimal(v.toString().trim());
        else ((String[]) cell)[0] = v.toString();
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        PFile.encodeOne(o, item, cell, -1, CharMap.rep);
        write(p, o.toByteArray(), "the storage SQLDATA or SQLIND points to");
    }

    /** the value at p, read as a value of layout item: a Long, Double, BigDecimal or String (OPEN, EXECUTE USING DESCRIPTOR) */
    public static Object loadAs(Object p, String item) {
        byte[] b = read(p, PFile.size(item), "the storage SQLDATA or SQLIND points to");
        Object cell = cellFor(item);
        PFile.decodeOne(b, new int[] {0}, item, cell, -1, CharMap.rep);
        if (cell instanceof long[]) return ((long[]) cell)[0];
        if (cell instanceof double[]) return ((double[]) cell)[0];
        if (cell instanceof BigDecimal[]) return ((BigDecimal[]) cell)[0];
        return ((String[]) cell)[0];
    }

    private static Object cellFor(String item) {
        switch (item.charAt(0)) {
            case 'B': case 'W': return new long[1];
            case 'E': return new double[1];
            case 'P': case 'K': return new BigDecimal[] {BigDecimal.ZERO};
            default: return new String[] {""};
        }
    }

    /** the based variable described by d is reached through p by overlaying bytes, not directly */
    static boolean needed(Object p, String d) {
        if (d == null) return false;
        Object[] t = target(p);
        if (t == null) return false;
        Desc x = desc(d);
        String lay = (String) t[1];
        long off = (Long) t[2];
        if (lay.equals(x.layout) && off == 0) return false;
        Ptr ptr = p instanceof Ptr ? (Ptr) p : null;
        if (ptr != null && ptr.base instanceof PArr && x.items.length == 1 && x.shapes[0] == null && lay.equals(x.items[0])
                && ptr.size == PFile.size(lay))
            return false; // a scalar over an element of an array of its own type
        if (ptr != null && ptr.count > 0 && lay.startsWith("S") && lay.substring(lay.indexOf('|') + 1).equals(x.layout))
            return false; // a structure over an element of an array of structures like it
        if (ptr != null && ptr.count > 0 && x.layout.equals(Mapping.elementLayout(lay)))
            return false; // the same, with IBM's mapping
        return true;
    }

    private static Object newStorage(Desc x, int i, Class<?> c) {
        int[] sh = x.shapes[i];
        if (sh == null) {
            if (c == long[].class) return new long[1];
            if (c == double[].class) return new double[1];
            if (c == BigDecimal[].class) return new BigDecimal[] {BigDecimal.ZERO};
            if (c == Object[].class) return new Object[1];
            return new String[] {""};
        }
        switch (x.kinds[i]) {
            case 0: return PArr.mkL(sh);
            case 1: return PArr.mkD(sh);
            case 3: return PArr.mkB(sh, 0);
            case 5: return PArr.mkO(sh, 0);
            default: return PArr.mkS(sh, "");
        }
    }

    /** the temporary holding member i of the based variable (desc d) over the storage p refers to */
    static Object make(Object p, int i, Class<?> c, String var, String d) {
        Desc x = desc(d);
        Object[] t = target(p);
        Object[] parts = (Object[]) t[0];
        String lay = (String) t[1];
        byte[] image = PFile.encode(parts, lay);
        if (x.mapping != null) return makeMapped(x, i, c, var, parts, lay, image, (Long) t[2]);
        long off = (Long) t[2] + x.offsets[i];
        int len = x.counts[i] * PFile.size(x.items[i]);
        int avail = len;
        if (off < 0 || off + len > image.length) {
            // a CHAR(n) overlay longer than what it covers, as in SUBSTR(p->CHARS,1,k) with CHARS CHAR(32000) BASED:
            // past the end of the storage it reads blanks, and a store there raises ERROR (see writeBack)
            if (off < 0 || off > image.length || x.items.length != 1 || x.shapes[0] != null || x.items[0].charAt(0) != 'C')
                throw RT.signal("ERROR", "BASED variable " + var + " extends beyond the storage its pointer refers to ("
                        + image.length + " bytes)");
            avail = (int) (image.length - off);
        }
        byte[] slice = java.util.Arrays.copyOfRange(image, (int) off, (int) off + len);
        if (avail < len) java.util.Arrays.fill(slice, avail, len, (byte) ' ');
        Object temp = newStorage(x, i, c);
        PFile.decode(slice, new Object[] {temp}, x.items[i]);
        View v = new View();
        v.parts = parts;
        v.layout = lay;
        v.item = x.items[i];
        v.var = var;
        v.off = (int) off;
        v.len = len;
        v.avail = avail;
        v.temp = temp;
        // the bytes as the value re-encodes them: data in another form of the same value (a packed sign F
        // rather than C) is not a change, to be written back over later stores into the storage
        v.snap = PFile.encode(new Object[] {temp}, x.items[i]);
        Map<Object, View> m = VIEWS.get();
        m.put(temp, v);
        if (temp instanceof PArr) {
            PArr a = (PArr) temp;
            m.put(Ptrs.backing(a, a.l != null ? long[].class : a.d != null ? double[].class : a.b != null ? BigDecimal[].class
                    : a.o != null ? Object[].class : String[].class), v);
        }
        any = true;
        return temp;
    }

    /** make: member i of a structure that IBM's mapping places, at byte off of the storage's image */
    private static Object makeMapped(Desc x, int i, Class<?> c, String var, Object[] parts, String lay, byte[] image, long off) {
        Mapping.Leaf l = x.mapping.leaves[i];
        long base = off * 8;
        int n = Mapping.count(l);
        long last = base + Mapping.position(l, n > 0 && l.ext.length > 0 ? n - 1 : -1) + l.bits;
        if (off < 0 || last > 8L * image.length)
            throw RT.signal("ERROR", "BASED variable " + var + " extends beyond the storage its pointer refers to ("
                    + image.length + " bytes)");
        Object temp = newStorage(x, i, c);
        Mapping.decodeLeaf(l, temp, image, base, CharMap.rep);
        View v = new View();
        v.parts = parts;
        v.layout = lay;
        v.item = x.items[i];
        v.var = var;
        v.leaf = l;
        v.baseBits = base;
        v.temp = temp;
        v.snap = PFile.encode(new Object[] {temp}, x.items[i]);
        Map<Object, View> m = VIEWS.get();
        m.put(temp, v);
        if (temp instanceof PArr) {
            PArr a = (PArr) temp;
            m.put(Ptrs.backing(a, a.l != null ? long[].class : a.d != null ? double[].class : a.b != null ? BigDecimal[].class
                    : a.o != null ? Object[].class : String[].class), v);
        }
        any = true;
        return temp;
    }

    private static void writeBack(View v) {
        byte[] now = PFile.encode(new Object[] {v.temp}, v.item);
        if (java.util.Arrays.equals(now, v.snap)) return;
        if (v.leaf != null) {
            byte[] image = PFile.encode(v.parts, v.layout);
            Mapping.encodeLeaf(v.leaf, v.temp, image, v.baseBits, CharMap.rep);
            PFile.decode(image, v.parts, v.layout);
            v.snap = now;
            return;
        }
        for (int i = v.avail; i < v.len; i++)
            if (now[i] != v.snap[i])
                throw RT.signal("ERROR", "a store into BASED variable " + v.var + " goes past the end of the storage its pointer"
                        + " refers to (" + v.avail + " bytes from the pointer)");
        byte[] image = PFile.encode(v.parts, v.layout);
        System.arraycopy(now, 0, image, v.off, v.avail);
        PFile.decode(image, v.parts, v.layout);
        v.snap = now;
    }

    /** after a store into a (possible) overlay temporary held in the Java array arr: put its bytes back */
    public static void flush(Object arr) {
        View v = VIEWS.get().get(arr);
        if (v != null) writeBack(v);
    }

    /** after a statement that may have changed overlay temporaries as a whole (arrays, structures, GET, READ) */
    public static void flushAll() {
        Map<Object, View> m = VIEWS.get();
        if (m.isEmpty()) return;
        for (View v : new java.util.ArrayList<>(new java.util.LinkedHashSet<>(m.values()))) writeBack(v);
    }
}
