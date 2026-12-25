package pli.runtime;

import java.math.BigDecimal;

/**
 * Called by the IDE's debugger (through the Java debug interface) while the program is stopped:
 * shows the values of PL/I variables. format is pli.compiler.DebugInfo.VarInfo.format: L (FIXED
 * BINARY), Dp (FLOAT of precision p), Bq (FIXED DECIMAL of scale q), C (CHARACTER), T (BIT), Xp:f
 * (COMPLEX), P (POINTER), O (anything else).
 */
public final class Dbg {
    private Dbg() {}

    /** loaded at start-up when debugging, so the debugger can call it */
    static void init() {}

    private static final int MAX_STRING = 300;

    /** the value of a scalar or the summary of an array, for its storage (a cell, a PArr or a Ctl) */
    public static String show(Object storage, String format) {
        try {
            if (storage == null) return "(no storage yet)";
            if (storage instanceof Ctl) {
                Object[] g = ((Ctl) storage).peek();
                if (g.length == 0) return "(not allocated)";
                String v = show(g[g.length - 1], format);
                return g.length == 1 ? v : v + "   (generation " + g.length + ")";
            }
            if (storage instanceof PArr) {
                PArr a = (PArr) storage;
                StringBuilder sb = new StringBuilder("(" + shape(a) + ")  ");
                int n = Math.min(a.size, 8);
                for (int i = 0; i < n; i++) {
                    if (i > 0) sb.append("  ");
                    sb.append(elem(a, i, format));
                }
                if (a.size > n) sb.append("  …");
                return sb.toString();
            }
            return value(cell(storage), format);
        } catch (RuntimeException e) {
            return "(cannot show: " + e + ")";
        }
    }

    /** the current generation of a CONTROLLED variable, or the storage itself */
    public static Object unwrap(Object storage) {
        if (storage instanceof Ctl) {
            Object[] g = ((Ctl) storage).peek();
            return g.length == 0 ? null : g[g.length - 1];
        }
        return storage;
    }

    /** the bounds of an array, as 1:10,0:3; null if storage is not an array */
    public static String shape(Object storage) {
        Object s = unwrap(storage);
        if (!(s instanceof PArr)) return null;
        PArr a = (PArr) s;
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < a.lo.length; k++) {
            if (k > 0) sb.append(',');
            sb.append(a.lo[k]).append(':').append(a.lo[k] + a.ext[k] - 1);
        }
        return sb.toString();
    }

    public static int size(Object storage) {
        Object s = unwrap(storage);
        return s instanceof PArr ? ((PArr) s).size : 0;
    }

    /** elements from..from+count-1 of an array, separated by \u0001 (one call, for the debugger) */
    public static String elems(Object storage, int from, int count, String format) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(from + count, size(storage));
        for (int i = from; i < n; i++) {
            if (i > from) sb.append('\u0001');
            sb.append(elem(storage, i, format));
        }
        return sb.toString();
    }

    /** element i (in storage order) of an array */
    public static String elem(Object storage, int i, String format) {
        try {
            PArr a = (PArr) unwrap(storage);
            Object v;
            if (a.l != null) v = a.l[i];
            else if (a.d != null) v = a.d[i];
            else if (a.b != null) v = a.b[i];
            else if (a.s != null) v = a.s[i];
            else v = a.o[i];
            return value(v, format);
        } catch (RuntimeException e) {
            return "(cannot show: " + e + ")";
        }
    }

    // ---------------------------------------------------------------- raw values, for watch expressions

    /**
     * A value as the debugger's expression evaluator reads it: a kind letter, ':', then the value
     * exactly: L:123 (FIXED BINARY), B:12.34 (FIXED DECIMAL), D:1.5 (FLOAT, Java syntax),
     * C:text, T:0101 (BIT), N: (no value), or O:shown (anything else, shown as it is).
     */
    public static String raw(Object storage, String format) {
        try {
            Object s = unwrap(storage);
            if (s == null) return "N:";
            if (s instanceof PArr) return "O:" + show(storage, format);
            return rawValue(cell(s), format);
        } catch (RuntimeException e) {
            return "N:" + e;
        }
    }

    /** element i (in storage order) of an array, raw */
    public static String rawElem(Object storage, int i, String format) {
        try {
            PArr a = (PArr) unwrap(storage);
            Object v;
            if (a.l != null) v = a.l[i];
            else if (a.d != null) v = a.d[i];
            else if (a.b != null) v = a.b[i];
            else if (a.s != null) v = a.s[i];
            else v = a.o[i];
            return rawValue(v, format);
        } catch (RuntimeException e) {
            return "N:" + e;
        }
    }

    /** every element of an array, raw, separated by \u0001 (at most max) */
    public static String rawAll(Object storage, int max, String format) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(size(storage), max);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append('\u0001');
            sb.append(rawElem(storage, i, format));
        }
        return sb.toString();
    }

    private static String rawValue(Object v, String f) {
        if (v == null) return "N:";
        char k = f.isEmpty() ? 'O' : f.charAt(0);
        switch (k) {
            case 'L': return "L:" + v;
            case 'B': return "B:" + ((BigDecimal) v).toPlainString();
            case 'D': return "D:" + v;
            case 'C': return "C:" + v;
            case 'T': return "T:" + v;
            default: return "O:" + value(v, f);
        }
    }

    // ---------------------------------------------------------------- logpoints

    /** start and end of a logpoint's message in the program's output (the IDE shows it in its own style) */
    public static final char LOG_START = '\u001E', LOG_END = '\u001F';

    /** the program stopped in the debugger: show what it has printed so far */
    public static void flush() {
        RT.out.flush();
    }

    /** a logpoint's message: written in the program's own output, so it comes in order with what it printed */
    public static void log(String message) {
        synchronized (RT.out) {
            RT.out.print(LOG_START + message.replace(LOG_START, ' ').replace(LOG_END, ' ') + LOG_END);
            RT.out.flush();
        }
    }

    // ---------------------------------------------------------------- setting values (the debugger)

    /**
     * Give a variable (index -1) or an element of an array (index in storage order) a new value,
     * converted as PL/I assignment converts it. type: Lp (FIXED BINARY(p)), Bp,q (FIXED DECIMAL),
     * D (FLOAT), C[V]n (CHARACTER(n) [VARYING]; * for a parameter's length), T[V]n (BIT), P
     * (POINTER: only NULL). value: as raw() gives values (N: or L: number, F: or D: float, C:, T:,
     * O:NULL). Returns null, or why the value cannot be given.
     */
    public static String set(Object storage, int index, String type, String value) {
        try {
            Object s = unwrap(storage);
            if (s == null) return "the variable is not allocated";
            Object cur;
            if (s instanceof PArr) {
                PArr a = (PArr) s;
                if (index < 0 || index >= a.size) return "no such element";
                cur = a.l != null ? (Object) a.l[index] : a.d != null ? (Object) a.d[index] : a.b != null ? a.b[index]
                        : a.s != null ? a.s[index] : a.o[index];
            } else {
                cur = cell(s);
            }
            Object v = convert(type, value, cur);
            if (s instanceof PArr) {
                PArr a = (PArr) s;
                if (a.l != null) a.l[index] = (Long) v;
                else if (a.d != null) a.d[index] = (Double) v;
                else if (a.b != null) a.b[index] = (BigDecimal) v;
                else if (a.s != null) a.s[index] = (String) v;
                else a.o[index] = v;
            } else if (s instanceof long[]) {
                ((long[]) s)[0] = (Long) v;
            } else if (s instanceof double[]) {
                ((double[]) s)[0] = (Double) v;
            } else if (s instanceof Object[]) {
                ((Object[]) s)[0] = v;
            } else {
                return "this kind of variable cannot be set";
            }
            return null;
        } catch (SetError e) {
            return e.getMessage();
        } catch (RuntimeException e) {
            return "cannot set it: " + e;
        }
    }

    private static final class SetError extends RuntimeException {
        SetError(String m) { super(m); }
    }

    private static Object convert(String type, String value, Object cur) {
        char tk = type.charAt(0);
        char vk = value.charAt(0);
        String v = value.substring(2);
        switch (tk) {
            case 'L': {
                int p = Integer.parseInt(type.substring(1));
                BigDecimal n = number(vk, v).setScale(0, java.math.RoundingMode.DOWN);
                if (n.abs().compareTo(BigDecimal.valueOf(2).pow(Math.min(p, 63))) >= 0)
                    throw new SetError("SIZE: " + n.toPlainString() + " does not fit in FIXED BINARY(" + p + ")");
                return n.longValueExact();
            }
            case 'B': {
                String[] pq = type.substring(1).split(",");
                int p = Integer.parseInt(pq[0]), q = Integer.parseInt(pq[1]);
                BigDecimal n = number(vk, v).setScale(q, java.math.RoundingMode.DOWN);
                if (n.precision() - n.scale() > p - q && n.signum() != 0)
                    throw new SetError("SIZE: " + n.toPlainString() + " does not fit in FIXED DECIMAL(" + p + "," + q + ")");
                return n;
            }
            case 'D':
                if (vk == 'F' || vk == 'D') return Double.parseDouble(v);
                return number(vk, v).doubleValue();
            case 'C': {
                boolean varying = type.charAt(1) == 'V';
                String ls = type.substring(varying ? 2 : 1);
                String t = vk == 'C' || vk == 'T' ? v : vk == 'N' || vk == 'L' || vk == 'B' ? new BigDecimal(v).toPlainString()
                        : vk == 'F' || vk == 'D' ? RT.fmtD(Double.parseDouble(v), 6).trim() : null;
                if (t == null) throw new SetError("cannot convert " + v + " to CHARACTER");
                int n = ls.equals("*") ? (varying ? Integer.MAX_VALUE : String.valueOf(cur == null ? "" : cur).length())
                        : Integer.parseInt(ls);
                if (t.length() > n) t = t.substring(0, n);
                else if (!varying) t = t + " ".repeat(n - t.length());
                return t;
            }
            case 'T': {
                boolean varying = type.charAt(1) == 'V';
                String ls = type.substring(varying ? 2 : 1);
                String t;
                if (vk == 'T') t = v;
                else if (vk == 'C') {
                    if (!v.matches("[01]*")) throw new SetError("CONVERSION: '" + v + "' is not a bit string (only 0s and 1s)");
                    t = v;
                } else {
                    BigDecimal n = number(vk, v).setScale(0, java.math.RoundingMode.DOWN).abs();
                    t = n.toBigInteger().toString(2);
                }
                int n = ls.equals("*") ? (varying ? Integer.MAX_VALUE : String.valueOf(cur == null ? "" : cur).length())
                        : Integer.parseInt(ls);
                if (t.length() > n) t = t.substring(0, n);
                else if (!varying) t = t + "0".repeat(n - t.length());
                return t;
            }
            case 'P':
                if (vk == 'O' && v.equals("NULL")) return null;
                throw new SetError("a pointer can only be set to NULL here");
            default:
                throw new SetError("this kind of variable cannot be set");
        }
    }

    private static BigDecimal number(char vk, String v) {
        switch (vk) {
            case 'N': case 'L': case 'B': return new BigDecimal(v);
            case 'F': case 'D': {
                double d = Double.parseDouble(v);
                if (Double.isNaN(d) || Double.isInfinite(d)) throw new SetError("not a finite number: " + v);
                return new BigDecimal(d);
            }
            case 'T': return v.isEmpty() ? BigDecimal.ZERO : new BigDecimal(new java.math.BigInteger(v, 2));
            case 'C': {
                String t = v.trim();
                try {
                    if (t.matches("[-+]?([0-9]+\\.?[0-9]*|\\.[0-9]+)")) return new BigDecimal(t);
                    return new BigDecimal(Double.parseDouble(t));
                } catch (NumberFormatException e) {
                    throw new SetError("CONVERSION: '" + v + "' is not a number");
                }
            }
            default:
                throw new SetError("not a number: " + v);
        }
    }

    private static Object cell(Object c) {
        if (c instanceof long[]) return ((long[]) c)[0];
        if (c instanceof double[]) return ((double[]) c)[0];
        if (c instanceof Object[]) return ((Object[]) c).length > 0 ? ((Object[]) c)[0] : null;
        return c;
    }

    private static String value(Object v, String f) {
        char k = f.isEmpty() ? 'O' : f.charAt(0);
        String arg = f.length() > 1 ? f.substring(1) : "";
        switch (k) {
            case 'L':
                return v instanceof Long ? RT.fmtL((Long) v) : String.valueOf(v);
            case 'D':
                return v instanceof Double ? RT.fmtD((Double) v, arg.isEmpty() ? 6 : Integer.parseInt(arg)).trim() : String.valueOf(v);
            case 'B':
                return v instanceof BigDecimal ? RT.fmtB((BigDecimal) v, Integer.parseInt(arg)) : String.valueOf(v);
            case 'C': {
                if (v == null) return "''";
                String s = v.toString();
                String more = s.length() > MAX_STRING ? "…" : "";
                if (!more.isEmpty()) s = s.substring(0, MAX_STRING);
                return "'" + s.replace("'", "''") + "'" + more;
            }
            case 'T':
                return "'" + (v == null ? "" : v) + "'B";
            case 'X': {
                if (v == null) return "(none)";
                String[] pf = arg.split(":");
                return RT.fmtCplx(v, Integer.parseInt(pf[0]), Integer.parseInt(pf[1]));
            }
            case 'P':
                return pointer(v);
            default:
                if (v == null) return "(none)";
                String s = v.toString();
                if (s.matches("pli\\.runtime\\.\\w+@[0-9a-f]+")) s = s.substring(11, s.indexOf('@'));
                return s;
        }
    }

    private static String pointer(Object v) {
        if (v == null) return "NULL";
        if (v instanceof Rec) {
            Rec r = (Rec) v;
            return "→ " + (r.view ? "" : "allocation of ") + r.name + (r.freed ? " (freed)" : "");
        }
        if (v instanceof Ptr) {
            Ptr p = (Ptr) v;
            String base = p.base instanceof Rec ? ((Rec) p.base).name : p.base instanceof PArr ? "an array" : "a variable";
            return "→ " + base + (p.offset() != 0 ? " + " + p.offset() + " bytes" : "");
        }
        return "→ " + v;
    }
}
