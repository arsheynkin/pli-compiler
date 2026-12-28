package pli.runtime;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * IBM's JSON built-in functions: JSONPUTVALUE, JSONPUTMEMBER, JSONGETVALUE, JSONGETMEMBER, the
 * JSONPUT and JSONGET functions for the punctuation ({ } [ ] : ,), and JSONVALID. They work on a
 * buffer of UTF-8 text given by a pointer and a number of bytes, and return the number of bytes
 * they wrote or read.
 *
 * <p>The compiler describes the variable a value is written from or read into as a shape: tokens
 * separated by NUL characters, in prefix order.
 *
 * <pre>
 *   O count (name omit node)...          a structure, as an object
 *   A dims node                          an array of dims dimensions; its bounds are those of the
 *                                        first leaf below it, whose array has these dimensions
 *   L leaf kind len varying scale prec numeric bit1
 *                                        an elementary item: leaves[leaf] is its array (a PArr,
 *                                        indexed by the subscripts of the arrays it is in), or its
 *                                        value as a string (written), or null (read: see value())
 * </pre>
 *
 * kind is that of Type.arrKind (0 FIXED BIN, 1 FLOAT, 2 CHARACTER or PICTURE, 3 FIXED DEC, 4 BIT).
 * prefix holds the subscripts of an element of an array of structures (as Longs), which select
 * the leaves' elements in their outer dimensions.
 *
 * <p>Options: bit 0, skip: names that are not in the structure are read over, in any order and
 * compared without case (a plic extension, JSON(SKIP)); otherwise, as IBM's, they must be in the
 * structure, in its order, as written.
 */
public final class Json {
    private Json() {}

    public static final int SKIP = 1;

    // ------------------------------------------------------------------ shapes

    abstract static class Node {}

    static final class Obj extends Node {
        final String[] names;
        final boolean[] omit;
        /** JSONOMIT / XMLOMIT 1, XMLATTR 2, XMLCONTENT 4, an unnamed item XMLCHAR leaves out 8 */
        final int[] flags;
        final Node[] members;

        Obj(int n) {
            names = new String[n];
            omit = new boolean[n];
            flags = new int[n];
            members = new Node[n];
        }
    }

    static final class Arr extends Node {
        int dims;
        Node elem;
        Leaf first;
    }

    static final class Leaf extends Node {
        int index, kind, len, scale, prec;
        boolean varying, numeric, bit1;
        /** a numeric picture's specification (for an array's elements), or null */
        String pic;
    }

    private static final java.util.Map<String, Node> SHAPES = new java.util.concurrent.ConcurrentHashMap<>();

    static Node shape(String s) {
        return SHAPES.computeIfAbsent(s, k -> {
            String[] t = k.split("\u0000", -1);
            int[] pos = {0};
            Node n = node(t, pos);
            if (pos[0] != t.length) throw new IllegalStateException("internal: JSON shape " + k);
            return n;
        });
    }

    private static Node node(String[] t, int[] p) {
        switch (t[p[0]++]) {
            case "O": {
                Obj o = new Obj(Integer.parseInt(t[p[0]++]));
                for (int i = 0; i < o.members.length; i++) {
                    o.names[i] = t[p[0]++];
                    o.flags[i] = Integer.parseInt(t[p[0]++]);
                    o.omit[i] = (o.flags[i] & 1) != 0;
                    o.members[i] = node(t, p);
                }
                return o;
            }
            case "A": {
                Arr a = new Arr();
                a.dims = Integer.parseInt(t[p[0]++]);
                a.elem = node(t, p);
                a.first = firstLeaf(a.elem);
                return a;
            }
            case "L": {
                Leaf l = new Leaf();
                l.index = Integer.parseInt(t[p[0]++]);
                l.kind = Integer.parseInt(t[p[0]++]);
                l.len = Integer.parseInt(t[p[0]++]);
                l.varying = t[p[0]++].equals("1");
                l.scale = Integer.parseInt(t[p[0]++]);
                l.prec = Integer.parseInt(t[p[0]++]);
                l.numeric = t[p[0]++].equals("1");
                l.bit1 = t[p[0]++].equals("1");
                String pic = t[p[0]++];
                l.pic = pic.isEmpty() ? null : pic;
                return l;
            }
            default:
                throw new IllegalStateException("internal: JSON shape token " + t[p[0] - 1]);
        }
    }

    static Leaf firstLeaf(Node n) {
        if (n instanceof Leaf) return ((Leaf) n).index < 0 ? null : (Leaf) n;
        if (n instanceof Arr) return ((Arr) n).first;
        for (Node m : ((Obj) n).members) {
            Leaf f = firstLeaf(m);
            if (f != null) return f;
        }
        return null;
    }

    /** the subscripts so far (0-based) of the arrays a node is in: the prefix's, then the array nodes' */
    static final class Pos {
        final int[] sub;
        int depth;

        Pos(int[] sub, int depth) {
            this.sub = sub;
            this.depth = depth;
        }
    }

    /** a leaf's element: its index in the leaf's array, by the subscripts so far */
    static int flat(PArr a, Pos at, String fn) {
        if (at.depth != a.lo.length) throw new IllegalStateException("internal: " + fn + " leaf has " + a.lo.length + " dimensions, not " + at.depth);
        int idx = 0;
        for (int d = 0; d < at.depth; d++) idx = idx * a.ext[d] + at.sub[d];
        return idx;
    }

    static Pos start(Object[] leaves, Object[] prefix, Node shape, String fn) {
        int k = prefix == null ? 0 : prefix.length;
        int max = k + maxDepth(shape);
        int[] sub = new int[Math.max(max, 1)];
        if (k > 0) {
            Leaf f = firstLeaf(shape);
            PArr a = f == null ? null : (PArr) leaves[f.index];
            for (int d = 0; d < k; d++) {
                long v = (Long) prefix[d];
                if (a == null) break;
                long o = v - a.lo[d];
                if (o < 0 || o >= a.ext[d])
                    throw RT.signal("SUBSCRIPTRANGE", fn + ": subscript " + v + " is outside " + a.lo[d] + ":" + (a.lo[d] + a.ext[d] - 1));
                sub[d] = (int) o;
            }
        }
        return new Pos(sub, k);
    }

    private static int maxDepth(Node n) {
        if (n instanceof Arr) return ((Arr) n).dims + maxDepth(((Arr) n).elem);
        if (n instanceof Obj) {
            int m = 0;
            for (Node c : ((Obj) n).members) m = Math.max(m, maxDepth(c));
            return m;
        }
        return 0;
    }

    // ------------------------------------------------------------------ writing

    /** JSONPUTVALUE(p, n, x) and JSONPUTMEMBER(p, n, x) (name not null): the bytes written, or needed if n is 0 */
    public static long putValue(Object p, long n, String shapeText, Object[] leaves, Object[] prefix, String name, String fn) {
        Node shape = shape(shapeText);
        StringBuilder sb = new StringBuilder();
        if (name != null) str(sb, name).append(':');
        emit(sb, shape, leaves, start(leaves, prefix, shape, fn));
        return out(p, n, sb.toString().getBytes(StandardCharsets.UTF_8), fn);
    }

    /** JSONPUTOBJECTSTART and the others: one character, written if n is more than 0 */
    public static long putChar(Object p, long n, String c, String fn) {
        if (n > 0) Views.write(p, new byte[] {(byte) c.charAt(0)}, fn);
        return 1;
    }

    private static long out(Object p, long n, byte[] b, String fn) {
        if (n == 0) return b.length;
        if (b.length > n)
            throw RT.signal("ERROR", fn + ": the JSON text needs " + b.length + " bytes, but the buffer has " + n);
        Views.write(p, b, fn);
        return b.length;
    }

    private static void emit(StringBuilder sb, Node node, Object[] leaves, Pos at) {
        if (node instanceof Leaf) {
            Leaf l = (Leaf) node;
            sb.append(text(l, leafValue(l, leaves, at)));
        } else if (node instanceof Arr) {
            Arr a = (Arr) node;
            emitArr(sb, a, 0, leaves, at);
        } else {
            Obj o = (Obj) node;
            sb.append('{');
            boolean first = true;
            for (int i = 0; i < o.members.length; i++) {
                if (o.omit[i] && o.members[i] instanceof Leaf && omitted((Leaf) o.members[i], leafValue((Leaf) o.members[i], leaves, at)))
                    continue;
                if (!first) sb.append(',');
                first = false;
                str(sb, o.names[i]).append(':');
                emit(sb, o.members[i], leaves, at);
            }
            sb.append('}');
        }
    }

    private static void emitArr(StringBuilder sb, Arr a, int d, Object[] leaves, Pos at) {
        PArr f = (PArr) leaves[a.first.index];
        int ext = f.ext[at.depth];
        sb.append('[');
        for (int i = 0; i < ext; i++) {
            if (i > 0) sb.append(',');
            at.sub[at.depth++] = i;
            if (d + 1 < a.dims) emitArr(sb, a, d + 1, leaves, at);
            else emit(sb, a.elem, leaves, at);
            at.depth--;
        }
        sb.append(']');
    }

    static String leafValue(Leaf l, Object[] leaves, Pos at) {
        Object v = leaves[l.index];
        if (v instanceof PArr) {
            PArr a = (PArr) v;
            int i = flat(a, at, "JSONPUT");
            return RT.elemStr(a, i, l.kind, l.kind == 3 ? l.scale : l.prec, false);
        }
        return (String) v;
    }

    static boolean omitted(Leaf l, String v) {
        if (l.kind == 2 && !l.numeric) return v.strip().isEmpty();
        if (l.kind == 4) return !v.contains("1");
        String t = number(v.strip(), l);
        if (t == null) return v.strip().isEmpty();
        try {
            return new BigDecimal(t).signum() == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** the JSON text of an elementary item's value */
    private static String text(Leaf l, String v) {
        switch (l.kind) {
            case 4:
                if (l.bit1) return v.equals("1") ? "true" : "false";
                return str(new StringBuilder(), v).toString();
            case 2:
                if (!l.numeric) return str(new StringBuilder(), l.varying ? v : stripEnd(v)).toString();
                // a numeric picture: its value, if the edited form reads as a number
                String t = number(v.replace(",", "").replace("$", "").strip(), l);
                return t != null ? t : str(new StringBuilder(), v.strip()).toString();
            default: {
                String n = number(v.strip(), l);
                if (n == null) throw RT.signal("ERROR", "JSONPUT: the value " + v.strip() + " cannot be written as a JSON number");
                return n;
            }
        }
    }

    private static String stripEnd(String s) {
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == ' ') e--;
        return s.substring(0, e);
    }

    /** a number in JSON's form: no + sign or leading point; a FLOAT in its shortest form; null if v is none */
    private static String number(String v, Leaf l) {
        String s = v;
        if (s.endsWith("CR") || s.endsWith("DB")) s = "-" + s.substring(0, s.length() - 2).strip();
        if (s.endsWith("-") && s.length() > 1) s = "-" + s.substring(0, s.length() - 1);
        if (s.startsWith("+")) s = s.substring(1);
        if (l.kind == 1) {
            try {
                double d = Double.parseDouble(s);
                if (Double.isNaN(d) || Double.isInfinite(d)) return null;
                if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
                String r = Double.toString(d);
                // as many digits as the FLOAT's precision gives
                BigDecimal b = new BigDecimal(r);
                if (l.prec > 0 && l.prec < 16) b = b.round(new java.math.MathContext(l.prec));
                r = b.stripTrailingZeros().toString();
                return r.replace("E+", "E");
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (s.startsWith("-.")) s = "-0." + s.substring(2);
        else if (s.startsWith(".")) s = "0" + s;
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?") ? s
                : s.matches("-?0[0-9]+(\\.[0-9]+)?") ? s.replaceFirst("^(-?)0+(?=[0-9])", "$1") : null;
    }

    private static StringBuilder str(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"');
    }

    // ------------------------------------------------------------------ reading

    /** a JSON value, parsed */
    private static final class Val {
        /** 'o' object, 'a' array, 's' string, 'n' number, 't' true, 'f' false, 'z' null */
        char type;
        String text;
        List<String> names;
        List<Val> items;
        /** the byte index (1-based) where it starts, for messages */
        int at;
    }

    /** the result of JSONGETVALUE or JSONGETMEMBER: the bytes read, and the values of the scalar items */
    public static final class Got {
        long read;
        String[] values;
    }

    /** JSONGETVALUE(p, n, x) and JSONGETMEMBER(p, n, x) (name not null) */
    public static Object getValue(Object p, long n, String shapeText, Object[] leaves, Object[] prefix, String name, int opts, String fn) {
        Node shape = shape(shapeText);
        Parser ps = new Parser(bytes(p, n, fn), fn);
        Val v;
        if (name != null) {
            ps.ws();
            int at = ps.pos + 1;
            Val nm = ps.value();
            if (nm.type != 's') throw ps.bad(at, "expected the member's name as a string");
            boolean same = (opts & SKIP) != 0 ? nm.text.equalsIgnoreCase(name) : nm.text.equals(name);
            if (!same) throw ps.bad(at, "the name \"" + nm.text + "\" is not " + name);
            ps.colon();
        }
        v = ps.value();
        Got g = new Got();
        g.values = new String[leaves.length];
        assign(shape, v, leaves, start(leaves, prefix, shape, fn), g, opts, fn, ps);
        g.read = ps.pos;
        return g;
    }

    /** JSONGETVALUE(p, n) and JSONGETMEMBER(p, n) (member): the value or the member read over */
    public static long skip(Object p, long n, boolean member, String fn) {
        Parser ps = new Parser(bytes(p, n, fn), fn);
        if (member) {
            ps.ws();
            int at = ps.pos + 1;
            if (ps.value().type != 's') throw ps.bad(at, "expected the member's name as a string");
            ps.colon();
        }
        ps.value();
        return ps.pos;
    }

    public static long read(Object got) { return ((Got) got).read; }

    /** the value read for scalar item i: 1 if there is one */
    public static int has(Object got, int i) { return ((Got) got).values[i] != null ? 1 : 0; }

    public static String value(Object got, int i) { return ((Got) got).values[i]; }

    /** JSONGETOBJECTSTART and the others: the bytes read (blanks and c), or 0 if c is not next */
    public static long getChar(Object p, long n, String c, String fn) {
        if (n <= 0) return 0;
        byte[] b = bytes(p, n, fn);
        int i = 0;
        while (i < b.length && isWs(b[i])) i++;
        return i < b.length && b[i] == c.charAt(0) ? i + 1 : 0;
    }

    /** JSONVALID(p, n): 0 if the n bytes are one JSON value, with blanks around it; else the index of the first bad byte */
    public static long valid(Object p, long n) {
        byte[] b = bytes(p, n, "JSONVALID");
        Parser ps = new Parser(b, "JSONVALID");
        try {
            ps.value();
            ps.ws();
            if (ps.pos < b.length) return ps.pos + 1;
            return 0;
        } catch (BadJson e) {
            return e.at;
        }
    }

    private static byte[] bytes(Object p, long n, String fn) {
        if (n <= 0) return new byte[0];
        return Views.read(p, n, fn);
    }

    private static void assign(Node node, Val v, Object[] leaves, Pos at, Got g, int opts, String fn, Parser ps) {
        if (node instanceof Leaf) {
            Leaf l = (Leaf) node;
            if (v.type == 'o' || v.type == 'a')
                throw ps.bad(v.at, "expected a single value, not " + (v.type == 'o' ? "an object" : "an array"));
            if (v.type == 'z') return; // null: the item is unchanged
            String s = scalar(l, v);
            Object target = leaves[l.index];
            if (target instanceof PArr) {
                PArr a = (PArr) target;
                RT.storeElem(a, flat(a, at, fn), s, l.kind, l.len, l.varying ? 1 : 0, l.scale);
            } else {
                g.values[l.index] = s;
            }
        } else if (node instanceof Arr) {
            assignArr((Arr) node, 0, v, leaves, at, g, opts, fn, ps);
        } else {
            Obj o = (Obj) node;
            if (v.type == 'z') return;
            if (v.type != 'o') throw ps.bad(v.at, "expected an object (a structure)");
            int next = 0;
            for (int k = 0; k < v.names.size(); k++) {
                String nm = v.names.get(k);
                int j = -1;
                if ((opts & SKIP) != 0) {
                    for (int i = 0; i < o.names.length && j < 0; i++) if (o.names[i].equalsIgnoreCase(nm)) j = i;
                    if (j < 0) continue;
                } else {
                    for (int i = next; i < o.names.length && j < 0; i++) if (o.names[i].equals(nm)) j = i;
                    if (j < 0) {
                        boolean earlier = false;
                        for (int i = 0; i < next; i++) if (o.names[i].equals(nm)) earlier = true;
                        throw ps.bad(v.items.get(k).at, "the name \"" + nm + "\" is "
                                + (earlier ? "out of the structure's order" : "not in the structure")
                                + " (JSON(SKIP) reads over names that are not)");
                    }
                    next = j + 1;
                }
                assign(o.members[j], v.items.get(k), leaves, at, g, opts, fn, ps);
            }
        }
    }

    private static void assignArr(Arr a, int d, Val v, Object[] leaves, Pos at, Got g, int opts, String fn, Parser ps) {
        if (v.type == 'z') return;
        if (v.type != 'a') throw ps.bad(v.at, "expected an array");
        PArr f = (PArr) leaves[a.first.index];
        int ext = f.ext[at.depth];
        int n = v.items.size();
        if (n > ext && (opts & SKIP) == 0)
            throw ps.bad(v.items.get(ext).at, "the array has more than " + ext + " elements");
        for (int i = 0; i < Math.min(n, ext); i++) {
            at.sub[at.depth++] = i;
            if (d + 1 < a.dims) assignArr(a, d + 1, v.items.get(i), leaves, at, g, opts, fn, ps);
            else assign(a.elem, v.items.get(i), leaves, at, g, opts, fn, ps);
            at.depth--;
        }
    }

    /** a JSON scalar as the string to convert to the item's type */
    private static String scalar(Leaf l, Val v) {
        switch (v.type) {
            case 't': return l.kind == 2 && !l.numeric ? "true" : "1";
            case 'f': return l.kind == 2 && !l.numeric ? "false" : "0";
            default: return v.text;
        }
    }

    // ------------------------------------------------------------------ the parser

    private static final class BadJson extends RuntimeException {
        final int at;

        BadJson(int at, String msg) {
            super(msg, null, false, false);
            this.at = at;
        }
    }

    private static boolean isWs(byte c) { return c == ' ' || c == '\t' || c == '\n' || c == '\r'; }

    private static final class Parser {
        final byte[] b;
        final String fn;
        int pos;

        Parser(byte[] b, String fn) {
            this.b = b;
            this.fn = fn;
        }

        /** invalid JSON: ERROR, with ONSUBCODE the index of the byte (from 1) */
        RuntimeException bad(int at, String msg) {
            if (fn.equals("JSONVALID")) throw new BadJson(at, msg);
            RT.CondInfo ci = new RT.CondInfo("ERROR", RT.oncodeOf("ERROR", msg, false));
            ci.subcode = at;
            RT.pendingInfo.set(ci);
            return RT.signal("ERROR", fn + ": " + msg + " at byte " + at + " of the JSON text");
        }

        void ws() {
            while (pos < b.length && isWs(b[pos])) pos++;
        }

        void colon() {
            ws();
            if (pos >= b.length || b[pos] != ':') throw bad(pos + 1, "expected a colon after the member's name");
            pos++;
        }

        Val value() {
            ws();
            if (pos >= b.length) throw bad(pos + 1, "expected a value, but the text ends");
            Val v = new Val();
            v.at = pos + 1;
            byte c = b[pos];
            switch (c) {
                case '{': {
                    pos++;
                    v.type = 'o';
                    v.names = new ArrayList<>();
                    v.items = new ArrayList<>();
                    ws();
                    if (pos < b.length && b[pos] == '}') {
                        pos++;
                        return v;
                    }
                    while (true) {
                        ws();
                        int at = pos + 1;
                        if (pos >= b.length || b[pos] != '"') throw bad(at, "expected a member's name in quotes");
                        v.names.add(string());
                        colon();
                        v.items.add(value());
                        ws();
                        if (pos < b.length && b[pos] == ',') {
                            pos++;
                            continue;
                        }
                        if (pos < b.length && b[pos] == '}') {
                            pos++;
                            return v;
                        }
                        throw bad(pos + 1, "expected , or } in an object");
                    }
                }
                case '[': {
                    pos++;
                    v.type = 'a';
                    v.items = new ArrayList<>();
                    ws();
                    if (pos < b.length && b[pos] == ']') {
                        pos++;
                        return v;
                    }
                    while (true) {
                        v.items.add(value());
                        ws();
                        if (pos < b.length && b[pos] == ',') {
                            pos++;
                            continue;
                        }
                        if (pos < b.length && b[pos] == ']') {
                            pos++;
                            return v;
                        }
                        throw bad(pos + 1, "expected , or ] in an array");
                    }
                }
                case '"':
                    v.type = 's';
                    v.text = string();
                    return v;
                case 't':
                    word("true");
                    v.type = 't';
                    return v;
                case 'f':
                    word("false");
                    v.type = 'f';
                    return v;
                case 'n':
                    word("null");
                    v.type = 'z';
                    return v;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        v.type = 'n';
                        v.text = number();
                        return v;
                    }
                    throw bad(pos + 1, "expected a value");
            }
        }

        void word(String w) {
            for (int i = 0; i < w.length(); i++) {
                if (pos >= b.length || b[pos] != w.charAt(i)) throw bad(pos + 1, "expected " + w);
                pos++;
            }
        }

        String number() {
            int s = pos;
            if (b[pos] == '-') pos++;
            if (pos < b.length && b[pos] == '0') pos++;
            else if (pos < b.length && b[pos] >= '1' && b[pos] <= '9') digits();
            else throw bad(pos + 1, "expected a digit");
            if (pos < b.length && b[pos] == '.') {
                pos++;
                if (pos >= b.length || b[pos] < '0' || b[pos] > '9') throw bad(pos + 1, "expected a digit after the point");
                digits();
            }
            if (pos < b.length && (b[pos] == 'e' || b[pos] == 'E')) {
                pos++;
                if (pos < b.length && (b[pos] == '+' || b[pos] == '-')) pos++;
                if (pos >= b.length || b[pos] < '0' || b[pos] > '9') throw bad(pos + 1, "expected a digit in the exponent");
                digits();
            }
            return new String(b, s, pos - s, StandardCharsets.ISO_8859_1);
        }

        void digits() {
            while (pos < b.length && b[pos] >= '0' && b[pos] <= '9') pos++;
        }

        /** a string, with pos at its opening quote: its characters (decoded from UTF-8) */
        String string() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= b.length) throw bad(pos + 1, "the string has no closing quote");
                int c = b[pos] & 0xff;
                if (c == '"') {
                    pos++;
                    return sb.toString();
                }
                if (c < 0x20) throw bad(pos + 1, "a control character in a string (write it as \\n, \\t or \\u00XX)");
                if (c == '\\') {
                    if (pos + 1 >= b.length) throw bad(pos + 1, "the string has no closing quote");
                    char e = (char) b[pos + 1];
                    pos += 2;
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': {
                            if (pos + 4 > b.length) throw bad(pos - 1, "\\u needs four hexadecimal digits");
                            int u = 0;
                            for (int i = 0; i < 4; i++) {
                                int d = Character.digit((char) b[pos + i], 16);
                                if (d < 0) throw bad(pos + i + 1, "\\u needs four hexadecimal digits");
                                u = u * 16 + d;
                            }
                            pos += 4;
                            sb.append((char) u);
                            break;
                        }
                        default:
                            throw bad(pos - 1, "an unknown escape \\" + e);
                    }
                    continue;
                }
                if (c < 0x80) {
                    sb.append((char) c);
                    pos++;
                    continue;
                }
                // a character of several bytes
                int n = c >= 0xf0 && c <= 0xf4 ? 4 : c >= 0xe0 ? 3 : c >= 0xc2 && c < 0xe0 ? 2 : 0;
                if (n == 0 || pos + n > b.length) throw bad(pos + 1, "a byte that is not UTF-8");
                for (int i = 1; i < n; i++) if ((b[pos + i] & 0xc0) != 0x80) throw bad(pos + i + 1, "a byte that is not UTF-8");
                sb.append(new String(b, pos, n, StandardCharsets.UTF_8));
                pos += n;
            }
        }
    }
}
