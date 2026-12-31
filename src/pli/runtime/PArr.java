package pli.runtime;

import java.math.BigDecimal;

/**
 * A PL/I array: a flat row-major vector plus per-dimension bounds.
 * Exactly one of l / d / s / b holds the data, depending on the element type.
 */
public final class PArr {
    public final int[] lo;
    public final int[] ext;
    public final int size;
    public long[] l;
    public double[] d;
    public String[] s;
    public BigDecimal[] b;
    /** POINTER, EVENT and TASK elements */
    public Object[] o;

    private PArr(int[] bounds) {
        int n = bounds.length / 2;
        lo = new int[n];
        ext = new int[n];
        int sz = 1;
        for (int i = 0; i < n; i++) {
            lo[i] = bounds[2 * i];
            int e = bounds[2 * i + 1] - bounds[2 * i] + 1;
            if (e < 0) e = 0;
            ext[i] = e;
            sz *= e;
        }
        size = sz;
    }

    public static PArr mkL(int[] bounds) {
        PArr a = new PArr(bounds);
        a.l = new long[a.size];
        return a;
    }

    public static PArr mkD(int[] bounds) {
        PArr a = new PArr(bounds);
        a.d = new double[a.size];
        return a;
    }

    public static PArr mkS(int[] bounds, String init) {
        PArr a = new PArr(bounds);
        a.s = new String[a.size];
        java.util.Arrays.fill(a.s, init);
        return a;
    }

    public static PArr mkB(int[] bounds, int scale) {
        PArr a = new PArr(bounds);
        a.b = new BigDecimal[a.size];
        java.util.Arrays.fill(a.b, BigDecimal.ZERO.setScale(Math.max(scale, 0)));
        return a;
    }

    /** what: 0 = POINTER (all NULL), 1 = EVENT, 2 = TASK */
    public static PArr mkO(int[] bounds, int what) {
        PArr a = new PArr(bounds);
        a.o = new Object[a.size];
        for (int i = 0; i < a.size; i++) a.o[i] = what == 1 ? new Event() : what == 2 ? new Task() : what == 3 ? Cplx.ZERO : null;
        return a;
    }

    /** an array of AREA(size) */
    public static PArr mkArea(int[] bounds, int size) {
        PArr a = new PArr(bounds);
        a.o = new Object[a.size];
        for (int i = 0; i < a.size; i++) a.o[i] = RT.newArea(size);
        return a;
    }

    private RuntimeException range(int dim, long v) {
        return RT.signal("SUBSCRIPTRANGE", "subscript " + v + " out of range "
                + lo[dim] + ":" + (lo[dim] + ext[dim] - 1) + " in dimension " + (dim + 1));
    }

    private int check(int dim, long v) {
        long k = v - lo[dim];
        if (k < 0 || k >= ext[dim]) {
            // with SUBSCRIPTRANGE disabled, the element is found as if the bound were not exceeded
            if (Conds.disabled("SUBSCRIPTRANGE")) return (int) k;
            throw range(dim, v);
        }
        return (int) k;
    }

    public int idx1(long i) {
        if (lo.length != 1) throw RT.signal("ERROR", "wrong number of subscripts");
        return check(0, i);
    }

    public int idx2(long i, long j) {
        if (lo.length != 2) throw RT.signal("ERROR", "wrong number of subscripts");
        return check(0, i) * ext[1] + check(1, j);
    }

    public int idx3(long i, long j, long k) {
        if (lo.length != 3) throw RT.signal("ERROR", "wrong number of subscripts");
        return (check(0, i) * ext[1] + check(1, j)) * ext[2] + check(2, k);
    }

    public int idxN(long[] subs) {
        if (lo.length != subs.length) throw RT.signal("ERROR", "wrong number of subscripts");
        int r = 0;
        for (int i = 0; i < subs.length; i++) r = r * ext[i] + check(i, subs[i]);
        return r;
    }

    private int dimIndex(long dim) {
        if (dim < 1 || dim > lo.length) throw RT.signal("ERROR", "dimension " + dim + " does not exist");
        return (int) dim - 1;
    }

    public long lbound(long dim) { return lo[dimIndex(dim)]; }

    public long hbound(long dim) { int k = dimIndex(dim); return lo[k] + ext[k] - 1; }

    public long dim(long dim) { return ext[dimIndex(dim)]; }

    private int fillCount(int start, int n) {
        if (n < 0) n = size - start;
        if (start + n > size) throw RT.signal("ERROR", "too many INITIAL values for array");
        return n;
    }

    public void fillL(int start, int n, long v) {
        n = fillCount(start, n);
        for (int i = 0; i < n; i++) l[start + i] = v;
    }

    public void fillD(int start, int n, double v) {
        n = fillCount(start, n);
        for (int i = 0; i < n; i++) d[start + i] = v;
    }

    public void fillS(int start, int n, String v) {
        n = fillCount(start, n);
        for (int i = 0; i < n; i++) s[start + i] = v;
    }

    /** for CHAR(*) elements: each keeps its own length (padded or truncated) */
    public void fillSFit(int start, int n, String v) {
        n = fillCount(start, n);
        for (int i = 0; i < n; i++) s[start + i] = RT.fitLike(v, s[start + i]);
    }

    public void fillB(int start, int n, BigDecimal v) {
        n = fillCount(start, n);
        for (int i = 0; i < n; i++) b[start + i] = v;
    }

    public void fillO(int start, int n, Object v) {
        n = fillCount(start, n);
        for (int i = 0; i < n; i++) o[start + i] = v;
    }

    /**
     * INITIAL((n)(a, b, ...)): the len elements from start were set to the group once; copies them
     * times more after it, so a large factor does not need code for each element.
     */
    public void repeatBlock(int start, int len, int times) {
        if (len <= 0 || times <= 0) return;
        if ((long) start + (long) len * (times + 1) > size) throw RT.signal("ERROR", "too many INITIAL values for array");
        Object a = l != null ? l : d != null ? d : s != null ? s : b != null ? b : o;
        for (int k = 1; k <= times; k++) System.arraycopy(a, start, a, start + k * len, len);
    }

    /** Whole-array assignment A = B (same element representation, same element count). */
    public void copyFrom(PArr o) {
        if (o.size != size) throw RT.signal("ERROR", "array assignment with different sizes");
        if (l != null && o.l != null) System.arraycopy(o.l, 0, l, 0, size);
        else if (d != null && o.d != null) System.arraycopy(o.d, 0, d, 0, size);
        else if (s != null && o.s != null) System.arraycopy(o.s, 0, s, 0, size);
        else if (b != null && o.b != null) System.arraycopy(o.b, 0, b, 0, size);
        else if (this.o != null && o.o != null) System.arraycopy(o.o, 0, this.o, 0, size);
        else throw RT.signal("ERROR", "array assignment between different element types");
    }
}
