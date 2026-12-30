package pli.runtime;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * IBM's structure mapping: where each elementary item of a structure is in its bytes, with ALIGNED
 * items on their boundaries (halfword, fullword, doubleword), padding between them kept as small as
 * IBM's pairing rules make it, UNALIGNED BIT strings packed into bits, and arrays of structures laid
 * out element by element.
 *
 * <p>A mapped layout is "M|" and a tree: a structure is <code>{[dims]member~member...}</code>, an
 * elementary item is its record item (see PFile), then ^ if it is ALIGNED, then its own [dims]. A
 * dimension is its number of elements, or * when that is known only at run time (it is then taken
 * from the storage). The elementary items are in the order of the storage's parts.
 *
 * <p>The rules are those of "Structure mapping" in IBM's Language Reference: pairs are mapped from
 * the deepest minor structure outwards; the first item of a pair begins at its offset from a
 * doubleword boundary, the second at its first valid position after it, and the first is then
 * moved towards the second as far as its alignment allows. Positions are in bits.
 */
public final class Mapping {
    /** an elementary item of the layout */
    public static final class Leaf {
        String item;
        boolean aligned;
        /** bits from the start of the structure to the first element */
        long base;
        /** for each dimension, outermost first: the elements, and the bits from one to the next */
        int[] ext;
        long[] stride;
        /** bits of one element */
        long bits;
        boolean packedBits() { return item.charAt(0) == 'T' && !aligned; }

        /** bits from the start of the structure to the first element */
        public long base() { return base; }
    }

    private static final class Node {
        boolean struct;
        String item;
        boolean aligned;
        int[] dims;          // -1: from the storage
        List<Node> kids = new ArrayList<>();
        int leaf;            // the part index of an elementary item
    }

    /** a mapped item or unit: its length and alignment in bits, its offset from a doubleword boundary, its leaves */
    private static final class Unit {
        long len, align, off;
        List<long[]> pos = new ArrayList<>();   // {leaf, base}
        List<List<long[]>> dims = new ArrayList<>(); // for each leaf, the {extent, stride} of the arrays it is in, outermost first
    }

    public final Leaf[] leaves;
    /** the bits the structure takes, and its alignment in bits */
    public final long bits, align;

    private Mapping(Leaf[] leaves, long bits, long align) {
        this.leaves = leaves;
        this.bits = bits;
        this.align = align;
    }

    public int bytes() { return (int) ((bits + 7) / 8); }

    private static final Map<String, Mapping> CACHE = new ConcurrentHashMap<>();

    /** the mapping of a layout whose dimensions are all constant (null if one is not) */
    public static Mapping of(String layout) {
        if (layout.indexOf('*') >= 0) return null;
        return CACHE.computeIfAbsent(layout, l -> build(parse(l), null));
    }

    /** the mapping of a layout over storage whose parts give the dimensions written * */
    public static Mapping of(String layout, Object[] parts) {
        if (layout.indexOf('*') < 0) return of(layout);
        Node root = parse(layout);
        StringBuilder key = new StringBuilder(layout).append('#');
        for (Object p : parts) {
            if (p instanceof PArr) for (int e : ((PArr) p).ext) key.append(e).append(',');
            key.append(';');
        }
        return CACHE.computeIfAbsent(key.toString(), k -> build(root, parts));
    }

    /** STORAGE of a structure whose dimensions are known only at run time */
    public static long size(Object[] parts, String layout) {
        return of(layout, parts).bytes();
    }

        public static boolean is(String layout) { return layout != null && layout.startsWith("M|"); }

    // ------------------------------------------------------------------ parsing

    private static Node parse(String layout) {
        int[] at = {2};
        int[] leafNo = {0};
        Node n = node(layout, at, leafNo);
        if (at[0] != layout.length()) throw new IllegalStateException("layout " + layout);
        return n;
    }

    private static Node node(String s, int[] at, int[] leafNo) {
        Node n = new Node();
        if (s.charAt(at[0]) == '{') {
            n.struct = true;
            at[0]++;
            n.dims = dims(s, at);
            while (true) {
                n.kids.add(node(s, at, leafNo));
                char c = s.charAt(at[0]++);
                if (c == '}') break;
                if (c != '~') throw new IllegalStateException("layout " + s);
            }
            return n;
        }
        int from = at[0];
        while (at[0] < s.length() && "~{}[^".indexOf(s.charAt(at[0])) < 0) at[0]++;
        n.item = s.substring(from, at[0]);
        if (at[0] < s.length() && s.charAt(at[0]) == '^') {
            n.aligned = true;
            at[0]++;
        }
        n.dims = dims(s, at);
        n.leaf = leafNo[0]++;
        return n;
    }

    private static int[] dims(String s, int[] at) {
        if (at[0] >= s.length() || s.charAt(at[0]) != '[') return null;
        int close = s.indexOf(']', at[0]);
        String[] d = s.substring(at[0] + 1, close).split(":");
        at[0] = close + 1;
        int[] r = new int[d.length];
        for (int i = 0; i < d.length; i++) r[i] = d[i].equals("*") ? -1 : Integer.parseInt(d[i]);
        return r;
    }

    // ------------------------------------------------------------------ mapping

    /** the bits an item takes, and its alignment in bits */
    static long itemBits(String item, boolean aligned) {
        char k = item.charAt(0);
        if (k == 'T' && !aligned) return Integer.parseInt(item.substring(1));
        return 8L * PFile.size(item);
    }

    static long itemAlign(String item, boolean aligned) {
        char k = item.charAt(0);
        if (!aligned) return k == 'T' ? 1 : 8;
        switch (k) {
            case 'B': case 'W': case 'K': case 'A': {
                int n = PFile.size(item);
                return n >= 8 ? 64 : n >= 4 ? 32 : n >= 2 ? 16 : 8;
            }
            case 'E': case 'H': return PFile.size(item) >= 8 ? 64 : 32;
            case 'V': case 'U': case 'G': case 'J': case 'Y': case 'D': return 16;
            default: return 8;
        }
    }

    private static Mapping build(Node root, Object[] parts) {
        List<Leaf> out = new ArrayList<>();
        collect(root, out);
        Unit u = map(root, parts, out.toArray(new Leaf[0]));
        Leaf[] ls = out.toArray(new Leaf[0]);
        for (int i = 0; i < u.pos.size(); i++) {
            long[] p = u.pos.get(i);
            Leaf l = ls[(int) p[0]];
            l.base = p[1];
            List<long[]> d = u.dims.get(i);
            l.ext = new int[d.size()];
            l.stride = new long[d.size()];
            for (int k = 0; k < d.size(); k++) {
                l.ext[k] = (int) d.get(k)[0];
                l.stride[k] = d.get(k)[1];
            }
        }
        return new Mapping(ls, u.len, u.align);
    }

    private static void collect(Node n, List<Leaf> out) {
        if (!n.struct) {
            Leaf l = new Leaf();
            l.item = n.item;
            l.aligned = n.aligned;
            l.bits = itemBits(n.item, n.aligned);
            out.add(l);
            return;
        }
        for (Node k : n.kids) collect(k, out);
    }

    /** the first elementary item under a node: its storage gives the node's run-time dimensions */
    private static int firstLeaf(Node n) {
        while (n.struct) n = n.kids.get(0);
        return n.leaf;
    }

    private static Unit map(Node n, Object[] parts, Leaf[] leaves) {
        Unit u;
        if (!n.struct) {
            u = new Unit();
            u.len = itemBits(n.item, n.aligned);
            u.align = itemAlign(n.item, n.aligned);
            u.pos.add(new long[] {n.leaf, 0});
            u.dims.add(new ArrayList<>());
        } else {
            u = map(n.kids.get(0), parts, leaves);
            for (int i = 1; i < n.kids.size(); i++) u = pair(u, map(n.kids.get(i), parts, leaves));
            u.align = Math.max(u.align, 8); // a structure begins on a byte, even if it holds only bit strings
        }
        if (n.dims == null) return u;
        // an array: each element begins on the element's alignment, at the same offset from a doubleword
        int[] ext = new int[n.dims.length];
        for (int k = 0; k < ext.length; k++) {
            ext[k] = n.dims[k];
            if (ext[k] < 0) {
                int depth = dimsAbove(n, k);
                PArr a = parts == null ? null : (PArr) parts[firstLeaf(n)];
                if (a == null) throw new IllegalStateException("a run-time dimension without storage");
                ext[k] = a.ext[a.ext.length - depth];
            }
        }
        long stride = (u.len + u.align - 1) / u.align * u.align;
        long[] strides = new long[ext.length];
        long total = 1;
        for (int k = ext.length - 1; k >= 0; k--) {
            strides[k] = stride * total;
            total *= Math.max(ext[k], 0);
        }
        for (List<long[]> d : u.dims)
            for (int k = ext.length - 1; k >= 0; k--) d.add(0, new long[] {ext[k], strides[k]});
        u.len = stride * total;
        return u;
    }

    /** how many dimensions of the first leaf under n come from n's dimension k inwards (to find it in the leaf's extents) */
    private static int dimsAbove(Node n, int k) {
        int inner = n.dims.length - k;
        Node m = n;
        while (m.struct) {
            m = m.kids.get(0);
            if (m.dims != null) inner += m.dims.length;
        }
        return inner;
    }

    /** map a pair: a, then b at its first valid position after a, and a moved towards b as far as its alignment allows */
    private static Unit pair(Unit a, Unit b) {
        long sa = a.off;
        long end = sa + a.len;
        long bo = b.off % b.align;
        long p = end + Math.floorMod(bo - end, b.align);
        // a moves in whole bytes (or its alignment): what is first in a structure begins on a byte
        long step = Math.max(a.align, 8);
        long sa2 = sa + (p - a.len - sa) / step * step;
        Unit u = new Unit();
        u.align = Math.max(a.align, b.align);
        u.off = Math.floorMod(sa2, 64);
        u.len = p + b.len - sa2;
        long shiftB = p - sa2;
        u.pos.addAll(a.pos);
        u.dims.addAll(a.dims);
        for (long[] x : b.pos) u.pos.add(new long[] {x[0], x[1] + shiftB});
        u.dims.addAll(b.dims);
        return u;
    }

    // ------------------------------------------------------------------ encoding

    /** the bit position of element j (row-major) of leaf l, from the start of the structure */
    static long position(Leaf l, int j) {
        long p = l.base;
        if (j < 0) return p;
        for (int k = l.ext.length - 1; k >= 0; k--) {
            int e = Math.max(l.ext[k], 1);
            p += (j % e) * l.stride[k];
            j /= e;
        }
        return p;
    }

    /** the number of elements of leaf l */
    static int count(Leaf l) {
        int n = 1;
        for (int e : l.ext) n *= Math.max(e, 0);
        return n;
    }

    static byte[] encode(Object[] parts, String layout, CharMap cm) {
        Mapping m = of(layout, parts);
        byte[] image = new byte[m.bytes()];
        for (int i = 0; i < m.leaves.length; i++) encodeLeaf(m.leaves[i], parts[i], image, 0, cm);
        return image;
    }

    static int decode(byte[] rec, Object[] parts, String layout, CharMap cm) {
        Mapping m = of(layout, parts);
        for (int i = 0; i < m.leaves.length; i++) decodeLeaf(m.leaves[i], parts[i], rec, 0, cm);
        return m.bytes();
    }

    /** write the elements of storage p (leaf l) into image, the structure starting at bit at */
    static void encodeLeaf(Leaf l, Object p, byte[] image, long at, CharMap cm) {
        int n = p instanceof PArr ? ((PArr) p).size : 1;
        for (int j = 0; j < n; j++) {
            long pos = at + position(l, p instanceof PArr ? j : -1);
            if (l.packedBits()) {
                String s = RT.fitBit((String) PFile.elemOf(p, p instanceof PArr ? j : -1), (int) l.bits);
                for (int b = 0; b < s.length(); b++) {
                    long bit = pos + b;
                    int at8 = (int) (bit >> 3), sh = 7 - (int) (bit & 7);
                    if (at8 >= image.length) break;
                    if (s.charAt(b) == '1') image[at8] |= (byte) (1 << sh);
                    else image[at8] &= (byte) ~(1 << sh);
                }
                continue;
            }
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            PFile.encodeOne(o, l.item, p, p instanceof PArr ? j : -1, cm);
            byte[] b = o.toByteArray();
            int from = (int) (pos >> 3);
            System.arraycopy(b, 0, image, from, Math.min(b.length, image.length - from));
        }
    }

    /** read the elements of storage p (leaf l) from image, the structure starting at bit at */
    static void decodeLeaf(Leaf l, Object p, byte[] image, long at, CharMap cm) {
        int n = p instanceof PArr ? ((PArr) p).size : 1;
        for (int j = 0; j < n; j++) {
            int jj = p instanceof PArr ? j : -1;
            long pos = at + position(l, jj);
            if (l.packedBits()) {
                StringBuilder sb = new StringBuilder();
                for (int b = 0; b < l.bits; b++) {
                    long bit = pos + b;
                    int at8 = (int) (bit >> 3);
                    sb.append(at8 < image.length && (image[at8] >> (7 - (int) (bit & 7)) & 1) == 1 ? '1' : '0');
                }
                PFile.storeOf(p, jj, sb.toString());
                continue;
            }
            PFile.decodeOne(image, new int[] {(int) (pos >> 3)}, l.item, p, jj, cm);
        }
    }

    /** the layout of one element of an array of structures (its outermost dimensions removed), or null */
    public static String elementLayout(String layout) {
        if (!layout.startsWith("M|{[")) return null;
        int close = layout.indexOf(']');
        return "M|{" + layout.substring(close + 1);
    }
}
