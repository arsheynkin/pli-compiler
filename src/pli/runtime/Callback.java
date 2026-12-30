package pli.runtime;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/**
 * A PL/I procedure given to Java where it expects an interface (a callback): a java.lang.reflect.Proxy
 * of the interface whose abstract methods call the procedure through RT.callEntry.
 *
 * <p>The compiler checked the procedure against the interface and describes its parameters in sig: one
 * code for each, separated by ';', then '>' and the code of what it returns ('' for nothing):
 * L FIXED BINARY (and FIXED DECIMAL with no fraction), D FLOAT, Bq FIXED DECIMAL of scale q,
 * Cn CHARACTER(n), Vn CHARACTER(n) VARYING (-1: any length), Tn BIT(n), Un BIT(n) VARYING, O HANDLE JAVA.
 */
public final class Callback implements InvocationHandler {
    private final Object entry;
    private final String[] params;
    private final String ret;
    private final String what;

    private Callback(Object entry, String sig, String what) {
        this.entry = entry;
        int gt = sig.indexOf('>');
        String ps = sig.substring(0, gt);
        this.params = ps.isEmpty() ? new String[0] : ps.split(";");
        this.ret = sig.substring(gt + 1);
        this.what = what;
    }

    /** the object Java gets for the procedure (an Entry value): it implements iface */
    public static Object make(Object entry, Class<?> iface, String sig, String what) {
        if (entry == null) throw RT.signal("ERROR", "the ENTRY given to " + what + " has no value");
        RT.callbacksMade = true;
        ClassLoader cl = iface.getClassLoader();
        if (cl == null) cl = Callback.class.getClassLoader();
        return Proxy.newProxyInstance(cl, new Class<?>[] {iface}, new Callback(entry, sig, what));
    }

    @Override
    public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
        if (m.getDeclaringClass() == Object.class) {
            switch (m.getName()) {
                case "equals": return proxy == args[0];
                case "hashCode": return System.identityHashCode(proxy);
                default: return "PL/I procedure " + entry;
            }
        }
        if (!Modifier.isAbstract(m.getModifiers())) return InvocationHandler.invokeDefault(proxy, m, args);
        Object[] a = args == null ? new Object[0] : args;
        Object r = RT.runCallback(this, a, m);
        return r == RT.NO_RESULT ? defaultOf(m.getReturnType()) : toJava(r, m.getReturnType());
    }

    /** the call itself, in the PL/I world (RT.runCallback has set up the thread) */
    Object call(Object[] args) {
        Object[] cells = new Object[params.length];
        for (int i = 0; i < params.length; i++) cells[i] = cell(params[i], i < args.length ? args[i] : null);
        return RT.callEntry(entry, cells, what);
    }

    String what() { return what; }

    // ------------------------------------------------------------------ Java values for PL/I parameters

    private static Object cell(String code, Object v) {
        char k = code.charAt(0);
        String n = code.substring(1);
        switch (k) {
            case 'L': return new long[] {toLong(v)};
            case 'D': return new double[] {v instanceof Number ? ((Number) v).doubleValue() : toLong(v)};
            case 'B': return new BigDecimal[] {toDec(v).setScale(Integer.parseInt(n), RoundingMode.DOWN)};
            case 'C': return new String[] {fit(v == null ? "" : v.toString(), Integer.parseInt(n), ' ')};
            case 'V': return new String[] {cut(v == null ? "" : v.toString(), Integer.parseInt(n))};
            case 'T': return new String[] {fit(bits(v), Integer.parseInt(n), '0')};
            case 'U': return new String[] {cut(bits(v), Integer.parseInt(n))};
            case 'P': return new Object[] {JavaCall.ptr(v, "a Java argument for a POINTER parameter")};
            default: return new Object[] {v};
        }
    }

    private static long toLong(Object v) {
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof Boolean) return (Boolean) v ? 1 : 0;
        if (v instanceof Character) return (Character) v;
        return 0;
    }

    private static BigDecimal toDec(Object v) {
        if (v instanceof BigDecimal) return (BigDecimal) v;
        if (v instanceof BigInteger) return new BigDecimal((BigInteger) v);
        if (v instanceof Double || v instanceof Float) return BigDecimal.valueOf(((Number) v).doubleValue());
        return BigDecimal.valueOf(toLong(v));
    }

    private static String bits(Object v) {
        return v instanceof Boolean && (Boolean) v ? "1" : "0";
    }

    private static String fit(String s, int n, char pad) {
        if (s.length() == n) return s;
        if (s.length() > n) return s.substring(0, n);
        StringBuilder b = new StringBuilder(s);
        while (b.length() < n) b.append(pad);
        return b.toString();
    }

    private static String cut(String s, int max) {
        return max >= 0 && s.length() > max ? s.substring(0, max) : s;
    }

    // ------------------------------------------------------------------ the PL/I result for Java

    private Object toJava(Object r, Class<?> c) {
        if (c == void.class) return null;
        if (c == boolean.class || c == Boolean.class) {
            if (r instanceof String) return ((String) r).indexOf('1') >= 0;
            return r instanceof Number && ((Number) r).doubleValue() != 0;
        }
        if (c == long.class || c == Long.class) return num(r).longValue();
        if (c == int.class || c == Integer.class) return num(r).intValue();
        if (c == short.class || c == Short.class) return num(r).shortValue();
        if (c == byte.class || c == Byte.class) return num(r).byteValue();
        if (c == double.class || c == Double.class) return num(r).doubleValue();
        if (c == float.class || c == Float.class) return num(r).floatValue();
        if (c == char.class || c == Character.class) {
            String s = String.valueOf(r);
            return s.isEmpty() ? ' ' : s.charAt(0);
        }
        if (c == BigDecimal.class) return r instanceof BigDecimal ? r : BigDecimal.valueOf(num(r).doubleValue());
        if (c == BigInteger.class) return r instanceof BigDecimal ? ((BigDecimal) r).toBigInteger() : BigInteger.valueOf(num(r).longValue());
        if (c == String.class || c == CharSequence.class) return r == null ? null : r.toString();
        if (r == null || c.isInstance(r)) return r;
        throw RT.signal("ERROR", "the PL/I procedure " + entry + " returned a " + r.getClass().getName()
                + " to " + what + ", which needs a " + c.getName());
    }

    private Number num(Object r) {
        if (r instanceof Number) return (Number) r;
        throw RT.signal("ERROR", "the PL/I procedure " + entry + " returned " + (r == null ? "no value" : "a " + r.getClass().getName())
                + " to " + what + ", which needs a number");
    }

    /** what a callback that cannot run (the program has ended) gives back */
    static Object defaultOf(Class<?> c) {
        if (c == boolean.class) return false;
        if (c == char.class) return ' ';
        if (c == long.class) return 0L;
        if (c == int.class) return 0;
        if (c == short.class) return (short) 0;
        if (c == byte.class) return (byte) 0;
        if (c == double.class) return 0.0;
        if (c == float.class) return 0.0f;
        return null;
    }
}
