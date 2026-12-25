package pli.runtime;

import java.math.BigDecimal;
import java.math.BigInteger;

/** Run-time help for calls of Java methods (ENTRY ... OPTIONS(JAVA) EXTERNAL('pkg.Class.method')). */
public final class JavaCall {
    private JavaCall() {}

    /** a CHARACTER argument for a Java char parameter: its first character (a blank if it is empty) */
    public static char toChar(String s) {
        return s.isEmpty() ? ' ' : s.charAt(0);
    }

    /** a Java result for PL/I CHARACTER: its toString() (null: the null string) */
    public static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    public static String strC(char c) {
        return String.valueOf(c);
    }

    public static BigDecimal dec(Object o) {
        if (o == null) throw nullResult();
        if (o instanceof BigInteger) return new BigDecimal((BigInteger) o);
        return (BigDecimal) o;
    }

    public static BigInteger bigInt(BigDecimal d) {
        return d.toBigInteger();
    }

    public static long unboxL(Object o) {
        if (o == null) throw nullResult();
        return ((Number) o).longValue();
    }

    public static double unboxD(Object o) {
        if (o == null) throw nullResult();
        return ((Number) o).doubleValue();
    }

    public static int unboxZ(Boolean o) {
        if (o == null) throw nullResult();
        return o ? 1 : 0;
    }

    private static NullPointerException nullResult() {
        return new NullPointerException("the Java method returned null");
    }

    /** after the call: the CHARACTER(n) elements of an array the method may have changed, made n long again */
    public static void fitS(PArr a, int len) {
        String[] s = a.s;
        for (int i = 0; i < s.length; i++) {
            String v = s[i] == null ? "" : s[i];
            if (v.length() != len) v = v.length() > len ? v.substring(0, len) : v + " ".repeat(len - v.length());
            s[i] = v;
        }
    }

    /** VARYING CHARACTER elements: null (set by the method) becomes the null string, and too long is cut */
    public static void fitV(PArr a, int max) {
        String[] s = a.s;
        for (int i = 0; i < s.length; i++) {
            String v = s[i] == null ? "" : s[i];
            if (max >= 0 && v.length() > max) v = v.substring(0, max);
            s[i] = v;
        }
    }

    /**
     * An exception thrown by a Java method: PL/I's own signals pass through; anything else raises
     * ERROR (an ON ERROR unit runs; ONCODE is 1000), naming the entry and the Java exception.
     */
    public static Throwable error(Throwable t, String entry) {
        if (t instanceof PLIError || t instanceof GotoSignal || t instanceof VirtualMachineError) return t;
        String what = t.getClass().getName();
        String msg = t.getMessage();
        return RT.signal("ERROR", "the Java method " + entry + " threw " + what + (msg != null ? ": " + msg : ""));
    }
}
