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

    // ------------------------------------------------------------------ HANDLE JAVA values

    /** = and ^= of two Java objects: 0 when they are the same object (or both null) */
    public static int same(Object a, Object b) {
        return a == b ? 0 : 1;
    }

    /** o did not pass the class check of an assignment to HANDLE JAVA(cls): fine if it is null, else ERROR */
    public static void castFail(Object o, String cls) {
        if (o == null) return;
        throw RT.signal("ERROR", "a " + o.getClass().getName() + " cannot be assigned to a HANDLE JAVA('" + cls + "')");
    }

    /** the object an instance method is called on is not of the method's class */
    public static void notReceiver(Object o, String cls, String entry) {
        if (o == null) return; // recv reports it
        throw RT.signal("ERROR", entry + " was called on a " + o.getClass().getName() + ", which is not a " + cls);
    }

    /** the object an instance method is called on: ERROR if it is null */
    public static Object recv(Object o, String entry) {
        if (o == null) throw RT.signal("ERROR", entry + " was called on a null object (SYSNULL)");
        return o;
    }

    /** the object whose field is used */
    public static Object recvField(Object o, String entry) {
        if (o == null) throw RT.signal("ERROR", "the field " + entry + " of a null object (SYSNULL) was used");
        return o;
    }

    private static RuntimeException notA(Object o, String what) {
        return RT.signal("ERROR", o == null ? "a null HANDLE JAVA (SYSNULL) has no " + what + " value"
                : "a " + o.getClass().getName() + " has no " + what + " value");
    }

    /** a Java object assigned to FIXED: a Number (or a Character, as its code) */
    public static long numL(Object o) {
        if (o instanceof BigDecimal) return ((BigDecimal) o).longValue();
        if (o instanceof Number) return ((Number) o).longValue();
        if (o instanceof Boolean) return (Boolean) o ? 1 : 0;
        throw notA(o, "numeric");
    }

    public static double numD(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        throw notA(o, "numeric");
    }

    public static BigDecimal numB(Object o) {
        if (o instanceof BigDecimal) return (BigDecimal) o;
        if (o instanceof BigInteger) return new BigDecimal((BigInteger) o);
        if (o instanceof Long || o instanceof Integer || o instanceof Short || o instanceof Byte) return BigDecimal.valueOf(((Number) o).longValue());
        if (o instanceof Number) return BigDecimal.valueOf(((Number) o).doubleValue());
        throw notA(o, "numeric");
    }

    /** a Java object assigned to BIT(1): a Boolean */
    public static int bool(Object o) {
        if (o instanceof Boolean) return (Boolean) o ? 1 : 0;
        throw notA(o, "BIT");
    }

    /** a PL/I value boxed for a HANDLE JAVA, or for a parameter of class Object, Number, ... */
    public static Object boxL(long v) {
        return v;
    }

    public static Object boxD(double v) {
        return v;
    }

    public static Object boxZ(int v) {
        return v != 0;
    }

    /**
     * RETURNS(POINTER) from a Java method that returns Object: o must be a pointer the program gave Java (or null,
     * NULL). An object Java made itself, such as a String or a number, is not one: ERROR.
     */
    public static Object ptr(Object o, String entry) {
        if (o instanceof String || o instanceof Number || o instanceof Boolean || o instanceof Character
                || o instanceof java.util.Collection || o instanceof java.util.Map)
            throw RT.signal("ERROR", entry + " returned a " + o.getClass().getName() + ", which is not a pointer"
                    + " (RETURNS(POINTER) takes back a pointer the program gave Java, or null for NULL)");
        return o;
    }

    /**
     * An exception thrown by a Java method: PL/I's own signals (a condition, GO TO, STOP or EXIT
     * in an ON-unit the call raised) pass through; anything else raises
     * ERROR (an ON ERROR unit runs; ONCODE is 1000), naming the entry and the Java exception.
     */
    public static Throwable error(Throwable t, String entry) {
        if (t instanceof PLIError || t instanceof GotoSignal || t instanceof StopSignal
                || t instanceof VirtualMachineError) return t;
        String what = t.getClass().getName();
        String msg = t.getMessage();
        return RT.signal("ERROR", "the Java method " + entry + " threw " + what + (msg != null ? ": " + msg : ""));
    }
}
