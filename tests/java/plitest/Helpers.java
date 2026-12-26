package plitest;

/** Java methods that tests/javacall.pli calls through OPTIONS(JAVA). */
public class Helpers {
    public static String greet(String who) { return "Hello, " + who.trim() + "!"; }
    public static long fact(int n) { return n <= 1 ? 1 : n * fact(n - 1); }
    public static double mean(double[] a) { double s = 0; for (double x : a) s += x; return s / a.length; }
    public static void doubleAll(long[] a) { for (int i = 0; i < a.length; i++) a[i] *= 2; }
    public static void shout(String[] a) { for (int i = 0; i < a.length; i++) a[i] = a[i].trim().toUpperCase() + "!"; }
    public static java.math.BigInteger pow2(int n) { return java.math.BigInteger.TWO.pow(n); }
    public static java.math.BigDecimal half(java.math.BigDecimal d) { return d.divide(java.math.BigDecimal.valueOf(2)); }
    public static int fail(int x) { throw new IllegalStateException("bad x " + x); }
    public static Integer next(Integer x) { return x + 1; }
    public static String nothing() { return null; }
    public static void say(String s) { System.out.println("[java] " + s); }
    public static char first(String s) { return s.charAt(0); }
    public static boolean even(long n) { return n % 2 == 0; }
    public static float third(float f) { return f / 3; }
    public static short narrow(short s) { return s; }
    public static String kind(long x) { return "long"; }
    public static String kind(double x) { return "double"; }
    public static String kind(String x) { return "String"; }
    public static String kind(char x) { return "char"; }

    /** fields that tests/javafields.pli reads and sets */
    public static int counter;
    public static String label = "start";
    public static final int LIMIT = 10;

    /** an object with fields of several kinds */
    public static class Box {
        public long n;
        public double x;
        public boolean flag;
        public char c = '?';
        public String name;
        public java.math.BigDecimal amount = java.math.BigDecimal.ZERO;
        public Box next;
        public final String id = "box";
        public String toString() { return "Box[" + n + " " + x + " " + flag + " " + c + " " + name + " " + amount + "]"; }
    }

    /** a nested class: named Helpers.Inner in EXTERNAL('...') */
    public static class Inner {
        public static String where() { return "inner"; }
    }
}
