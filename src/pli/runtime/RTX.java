package pli.runtime;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Map;

/**
 * Run-time support for the built-in functions that deal with the internal representation of
 * data (UNSPEC, HEX, STRING, HIGH, LOW, COLLATE, BOOL), with condition information (ONCODE,
 * ONCHAR, ONSOURCE, ONLOC), and with return codes, ordinals and string searching.
 *
 * <p>The internal representation is that of the IBM compilers except where the JVM differs:
 * FIXED BINARY is two's complement in 8, 16, 32 or 64 bits; FIXED DECIMAL is packed decimal;
 * FLOAT is IEEE binary floating point (32 bits up to 6 digits, else 64); CHARACTER is one byte
 * per character (ISO 8859-1), WIDECHAR and GRAPHIC two (UTF-16); VARYING has a 2-byte length
 * prefix and VARYINGZ a trailing '00'X; a POINTER is 64 bits.
 */
public final class RTX {
    private RTX() {}

    // ================================================================ return codes

    static volatile int retcode;

    public static void pliretc(long n) { retcode = (int) n; }

    /** environment variables set by PUTENV (Java cannot change the process's own) */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> ENV = new java.util.concurrent.ConcurrentHashMap<>();

    /** an environment variable, as PUTENV left it: the files' DD_ names, PLISQL_URL, ...; null if not set */
    public static String env(String name) {
        String v = ENV.get(name);
        return v != null ? v : System.getenv(name);
    }

    /** GETENV(name): the value, or the null string */
    public static String getenv(String name) {
        String v = env(name.strip());
        return v == null ? "" : v;
    }

    /** PUTENV('NAME=value'): '1'B, or '0'B if there is no = or no name */
    public static String putenv(String s) {
        s = s.stripTrailing();
        int eq = s.indexOf('=');
        if (eq <= 0 || s.substring(0, eq).isBlank()) return "0";
        ENV.put(s.substring(0, eq).strip(), s.substring(eq + 1));
        return "1";
    }

    public static long pliretv() { return retcode; }

    // ======================================================= condition information

    public static long oncode() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null ? 0 : ci.code;
    }

    public static String onloc() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null ? "" : ci.onloc;
    }

    public static String onsource() {
        RT.CondInfo ci = RT.currentInfo();
        if (ci == null || !ci.cond.equals("CONVERSION"))
            throw RT.signal("ERROR", "ONSOURCE can be used only in a CONVERSION ON-unit");
        return ci.onsource;
    }

    public static String onchar() {
        RT.CondInfo ci = RT.currentInfo();
        if (ci == null || !ci.cond.equals("CONVERSION"))
            throw RT.signal("ERROR", "ONCHAR can be used only in a CONVERSION ON-unit");
        return ci.onchar;
    }

    /** ONSOURCE = s: the field is converted again with the new value when the ON-unit returns */
    public static void setOnsource(String s) {
        RT.CondInfo ci = RT.currentInfo();
        if (ci == null || !ci.cond.equals("CONVERSION"))
            throw RT.signal("ERROR", "the ONSOURCE pseudovariable can be used only in a CONVERSION ON-unit");
        ci.onsource = RT.fitChar(s, ci.onsource.length());
        ci.onchar = ci.onsource.isEmpty() ? " " : String.valueOf(ci.onsource.charAt(Math.min(ci.charPos, ci.onsource.length() - 1)));
        ci.changed = true;
    }

    /** ONCHAR = c: replaces the character that could not be converted */
    public static void setOnchar(String c) {
        RT.CondInfo ci = RT.currentInfo();
        if (ci == null || !ci.cond.equals("CONVERSION"))
            throw RT.signal("ERROR", "the ONCHAR pseudovariable can be used only in a CONVERSION ON-unit");
        char x = c.isEmpty() ? ' ' : c.charAt(0);
        if (ci.onsource.isEmpty()) return;
        StringBuilder sb = new StringBuilder(ci.onsource);
        sb.setCharAt(ci.charPos, x);
        ci.onsource = sb.toString();
        ci.onchar = String.valueOf(x);
        ci.changed = true;
    }

    /** CHECK: run the ON-unit for CHECK(name) (or for CHECK); 1 if there was one, 0 to print the value */
    public static int check(String name) {
        RT.CondInfo ci = new RT.CondInfo("CHECK", 510);
        if (RT.invokeUnitPublic("CHECK:" + name, ci)) return 1;
        return RT.invokeUnitPublic("CHECK", ci) ? 1 : 0;
    }

    // ==================================================================== UNSPEC

    static String bits(long v, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = n - 1; i >= 0; i--) sb.append(i < 64 && ((v >>> i) & 1) != 0 ? '1' : '0');
        return sb.toString();
    }

    static long longOf(String b) {
        long v = 0;
        for (int i = 0; i < b.length(); i++) v = (v << 1) | (b.charAt(i) == '1' ? 1 : 0);
        return v;
    }

    /** the number of bits of a FIXED BINARY(p) value */
    public static int binBits(int p) { return p <= 7 ? 8 : p <= 15 ? 16 : p <= 31 ? 32 : 64; }

    public static String unspecL(long v, int bits) { return bits(v, bits); }

    public static long bitsToL(String b, int bits) {
        b = RT.fitBit(b, bits);
        long v = longOf(b);
        if (bits < 64) v = (v << (64 - bits)) >> (64 - bits);
        return v;
    }

    /** UNSIGNED FIXED BIN(64) */
    public static java.math.BigDecimal u64ToDec(long v) {
        return v >= 0 ? java.math.BigDecimal.valueOf(v) : new java.math.BigDecimal(Long.toUnsignedString(v));
    }

    public static long maxU64(long a, long b) { return Long.compareUnsigned(a, b) >= 0 ? a : b; }

    public static long minU64(long a, long b) { return Long.compareUnsigned(a, b) <= 0 ? a : b; }

    public static String u64ToBit(long v) {
        String b = Long.toBinaryString(v);
        return "0".repeat(64 - b.length()) + b;
    }

    public static long dblToU64(double d) {
        if (d < 9.223372036854775807E18) return (long) d;
        return new java.math.BigDecimal(d).toBigInteger().longValue();
    }

    /** UNSIGNED FIXED BINARY from its bits: no sign */
    public static long bitsToU(String b, int bits) {
        return longOf(RT.fitBit(b, bits));
    }

    public static String unspecD(double v, int bits) {
        if (PFile.hexadec) return bits(HexFloat.encode(v, bits == 32 ? 4 : 8), bits == 32 ? 32 : 64);
        return bits == 32 ? bits(Float.floatToIntBits((float) v) & 0xFFFFFFFFL, 32) : bits(Double.doubleToLongBits(v), 64);
    }

    public static double bitsToD(String b, int bits) {
        b = RT.fitBit(b, bits);
        if (PFile.hexadec) return HexFloat.decode(longOf(b), bits == 32 ? 4 : 8);
        return bits == 32 ? Float.intBitsToFloat((int) longOf(b)) : Double.longBitsToDouble(longOf(b));
    }

    /** packed decimal: two digits a byte, the sign (C or D) in the last half-byte */
    public static String unspecB(BigDecimal v, int prec, int scale) {
        BigInteger u = v.setScale(Math.max(scale, 0), RoundingMode.DOWN).unscaledValue();
        String digits = u.abs().toString();
        int nd = prec % 2 == 0 ? prec + 1 : prec;
        if (digits.length() > nd) digits = digits.substring(digits.length() - nd);
        digits = "0".repeat(nd - digits.length()) + digits;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < nd; i++) sb.append(bits(digits.charAt(i) - '0', 4));
        sb.append(u.signum() < 0 ? "1101" : "1100");
        return sb.toString();
    }

    public static BigDecimal bitsToB(String b, int prec, int scale) {
        int nd = prec % 2 == 0 ? prec + 1 : prec;
        b = RT.fitBit(b, 4 * (nd + 1));
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < nd; i++) {
            int d = (int) longOf(b.substring(4 * i, 4 * i + 4));
            if (d > 9) throw RT.signal("CONVERSION", "UNSPEC: '" + b + "'B is not valid packed decimal data");
            digits.append((char) ('0' + d));
        }
        int sign = (int) longOf(b.substring(4 * nd));
        if (sign < 10) throw RT.signal("CONVERSION", "UNSPEC: '" + b + "'B has no packed decimal sign");
        BigDecimal r = new BigDecimal(new BigInteger(digits.toString()), Math.max(scale, 0));
        return sign == 0xD || sign == 0xB ? r.negate() : r;
    }

    /** a character string: 8 (or, wide, 16) bits a character; VARYING: a 16-bit length first; VARYINGZ: a 0 byte after */
    public static String unspecS(String s, int wide, int varying, int varz) {
        int w = wide != 0 ? 16 : 8;
        StringBuilder sb = new StringBuilder();
        if (varying != 0 && varz == 0) sb.append(bits(s.length(), 16)); // the length prefix counts characters
        CharMap m = CharMap.rep;
        for (int i = 0; i < s.length(); i++) {
            int c = s.charAt(i);
            if (w == 8) c = m.toByte((char) c); // its byte in storage: Latin-1, or EBCDIC with DEFAULT(EBCDIC)
            sb.append(bits(c, w));
        }
        if (varz != 0) sb.append(bits(0, w));
        return sb.toString();
    }

    public static String bitsToS(String b, int wide, int varying, int varz, int len) {
        int w = wide != 0 ? 16 : 8;
        StringBuilder sb = new StringBuilder();
        int at = 0, n = len;
        if (varying != 0 && varz == 0) {
            b = RT.fitBit(b, Math.max(b.length(), 16));
            n = (int) longOf(b.substring(0, 16));
            if (n > len) n = len;
            at = 16;
        } else if (varying == 0) {
            b = RT.fitBit(b, w * len);
        }
        for (int i = 0; i < n && at + w <= b.length(); i++, at += w) {
            char c = (char) longOf(b.substring(at, at + w));
            if (w == 8) c = CharMap.rep.toChar(c);
            if (varz != 0 && c == 0) break;
            sb.append(c);
        }
        return sb.toString();
    }

    public static String unspecP(Object p) { return bits(Ptrs.value(p), 64); }

    /** UNSPEC of a pointer of n bits (32 with IBM's mapping) */
    public static String unspecP(Object p, int n) { return bits(Ptrs.value(p), n); }

    public static Object bitsToP(String b) { return Ptrs.pointerValue(longOf(RT.fitBit(b, 64))); }

    /** a pointer of n bits from bits: a number that is no pointer's address gives one that cannot be used */
    public static Object bitsToP(String b, int n) { return Ptrs.fromBytes(longOf(RT.fitBit(b, n))); }

    public static String unspecC(Object z) {
        Cplx c = Cplx.of(z);
        return unspecD(c.re, 64) + unspecD(c.im, 64);
    }

    public static Object bitsToC(String b) {
        b = RT.fitBit(b, 128);
        return new Cplx(bitsToD(b.substring(0, 64), 64), bitsToD(b.substring(64), 64));
    }

    // ========================================================== HEX, HIGH, LOW ...

    /** the bits of a value as hexadecimal digits, a byte at a time */
    public static String hex(String b) {
        int n = (b.length() + 7) / 8 * 8;
        b = RT.fitBit(b, n);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i += 4) sb.append("0123456789ABCDEF".charAt((int) longOf(b.substring(i, i + 4))));
        return sb.toString();
    }

    /** HEX with a separator between groups of 8 digits */
    public static String hexSep(String b, String sep) {
        String h = hex(b);
        if (sep.isEmpty()) return h;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < h.length(); i += 8) {
            if (i > 0) sb.append(sep.charAt(0));
            sb.append(h, i, Math.min(h.length(), i + 8));
        }
        return sb.toString();
    }

    /** HIGH(n): the character whose byte is 'FF'X (with DEFAULT(EBCDIC), EBCDIC's 'FF'X) */
    public static String high(long n) { return String.valueOf(CharMap.rep.toChar(0xFF)).repeat((int) Math.max(n, 0)); }

    public static String low(long n) { return String.valueOf(CharMap.rep.toChar(0)).repeat((int) Math.max(n, 0)); }

    /** the 256 characters in the order of their bytes */
    public static String collate() {
        StringBuilder sb = new StringBuilder(256);
        for (int i = 0; i < 256; i++) sb.append(CharMap.rep.toChar(i));
        return sb.toString();
    }

    public static long rank(String c) {
        if (c.length() != 1) throw RT.signal("ERROR", "RANK needs a single character; it was given '" + c + "'");
        char x = c.charAt(0);
        return x > 255 ? x : CharMap.rep.toByte(x);
    }

    public static String byteOf(long n) {
        if (n < 0 || n > 65535) throw RT.signal("ERROR", "BYTE(" + n + "): not a character code");
        return String.valueOf(n <= 255 ? CharMap.rep.toChar((int) n) : (char) n);
    }

    /** WCHARVAL(n): the WIDECHAR (UTF-16) character with code n, whatever the code page of CHARACTER data */
    public static String wcharVal(long n) {
        if (n < 0 || n > 65535) throw RT.signal("ERROR", "WCHARVAL(" + n + "): not a UTF-16 code");
        return String.valueOf((char) n);
    }

    /** BOOL(x, y, z): bit by bit, the bit of z chosen by the bits of x and y (00, 01, 10, 11) */
    public static String bool(String x, String y, String z) {
        if (z.length() != 4) z = RT.fitBit(z, 4);
        int n = Math.max(x.length(), y.length());
        x = RT.fitBit(x, n);
        y = RT.fitBit(y, n);
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) sb.append(z.charAt((x.charAt(i) == '1' ? 2 : 0) + (y.charAt(i) == '1' ? 1 : 0)));
        return sb.toString();
    }

    // ===================================================================== search

    /** SEARCH(s, c [, start]): the position of the first character of s that is in c, from start; 0 if none */
    public static long search(String s, String c, long start) {
        if (start < 1 || start > s.length() + 1) throw RT.strRange("SEARCH start " + start + " outside the string");
        for (int i = (int) start - 1; i < s.length(); i++) if (c.indexOf(s.charAt(i)) >= 0) return i + 1;
        return 0;
    }

    /** SEARCHR: the same, searching from the right */
    public static long searchr(String s, String c, long start) {
        if (start < 0 || start > s.length()) throw RT.strRange("SEARCHR start " + start + " outside the string");
        for (int i = (int) (start == 0 ? s.length() : start) - 1; i >= 0; i--) if (c.indexOf(s.charAt(i)) >= 0) return i + 1;
        return 0;
    }

    /** TALLY(s, t): how many times t occurs in s */
    public static long tally(String s, String t) {
        if (t.isEmpty()) return 0;
        long n = 0;
        for (int i = s.indexOf(t); i >= 0; i = s.indexOf(t, i + 1)) n++;
        return n;
    }

    // ===================================================================== arrays

    /** ALL / ANY of an array of bit strings: the bitwise AND / OR of its elements */
    public static String allAny(PArr a, int any) {
        int n = 0;
        for (String x : a.s) n = Math.max(n, x.length());
        char[] r = new char[n];
        java.util.Arrays.fill(r, any != 0 ? '0' : '1');
        for (String x : a.s) {
            String b = RT.fitBit(x, n);
            for (int i = 0; i < n; i++) {
                boolean one = b.charAt(i) == '1';
                if (any != 0 && one) r[i] = '1';
                if (any == 0 && !one) r[i] = '0';
            }
        }
        return new String(r);
    }

    static double elemD(PArr a, int i) {
        if (a.l != null) return a.l[i];
        if (a.d != null) return a.d[i];
        if (a.b != null) return a.b[i].doubleValue();
        return RT.strToDbl(a.s[i]);
    }

    /** POLY(a, x): a(m) + a(m+1)*x + ... + a(n)*x**(n-m) */
    public static double poly(PArr a, double x) {
        if (a.lo.length != 1) throw RT.signal("ERROR", "POLY needs a one-dimensional array");
        double r = 0;
        for (int i = a.size - 1; i >= 0; i--) r = r * x + elemD(a, i);
        return r;
    }

    /** POLY(a, b) with an array b: a(m) + a(m+1)*b(1) + a(m+2)*b(1)*b(2) + ... (the last b repeats) */
    public static double polyArr(PArr a, PArr b) {
        if (a.lo.length != 1 || b.lo.length != 1) throw RT.signal("ERROR", "POLY needs one-dimensional arrays");
        double r = 0, prod = 1;
        for (int i = 0; i < a.size; i++) {
            r += elemD(a, i) * prod;
            if (b.size > 0) prod *= elemD(b, Math.min(i, b.size - 1));
        }
        return r;
    }

    /** STRING of an array of character or bit strings: its elements one after another */
    public static String join(PArr a) {
        StringBuilder sb = new StringBuilder();
        for (String x : a.s) sb.append(x);
        return sb.toString();
    }

    public static BigDecimal picValueB(String chars, String pic) {
        if (VALIDATING.get() != null && !Pic.of(pic).valid(chars)) {
            validNote();
            return BigDecimal.ZERO;
        }
        return new BigDecimal(Pic.of(pic).deedit(chars));
    }

    public static double picValueD(String chars, String pic) {
        if (VALIDATING.get() != null && !Pic.of(pic).valid(chars)) {
            validNote();
            return 0;
        }
        return Double.parseDouble(Pic.of(pic).deedit(chars));
    }

    // ----------------------------------------------- VALID

    /** while VALID(x) reads x: whether bad data was found ([0] is 1) */
    private static final ThreadLocal<int[]> VALIDATING = new ThreadLocal<>();

    public static void validBegin() { VALIDATING.set(new int[1]); }

    static boolean validating() { return VALIDATING.get() != null; }

    public static String validEnd() {
        int[] v = VALIDATING.get();
        VALIDATING.remove();
        return v != null && v[0] != 0 ? "0" : "1";
    }

    /** bad data was found: true (and noted) while VALID reads its argument, else false (raise the condition) */
    static boolean validNote() {
        int[] v = VALIDATING.get();
        if (v == null) return false;
        v[0] = 1;
        return true;
    }

    // ==================================================================== ordinals

    /** the member name of an ordinal value; table is "value=NAME;" for each member */
    public static String ordName(long v, String table) {
        for (String e : table.split(";")) {
            int k = e.indexOf('=');
            if (k > 0 && Long.parseLong(e.substring(0, k)) == v) return e.substring(k + 1);
        }
        throw RT.signal("ERROR", "ORDINALNAME: " + v + " is not the value of a member of the ordinal");
    }

    /** the value after (step 1) or before (step -1) v among the members */
    public static long ordStep(long v, String table, int step, String what) {
        String[] es = table.split(";");
        for (int i = 0; i < es.length; i++) {
            int k = es[i].indexOf('=');
            if (Long.parseLong(es[i].substring(0, k)) != v) continue;
            int j = i + step;
            if (j < 0 || j >= es.length)
                throw RT.signal("ERROR", what + ": " + es[i].substring(k + 1) + " is the " + (step > 0 ? "last" : "first") + " member");
            return Long.parseLong(es[j].substring(0, es[j].indexOf('=')));
        }
        throw RT.signal("ERROR", what + ": " + v + " is not the value of a member of the ordinal");
    }

    // ==================================================================== FETCH / RELEASE

    private static final Map<String, Class<?>> fetched = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, java.net.URLClassLoader> loaders = new java.util.concurrent.ConcurrentHashMap<>();

    /** where FETCH looks for NAME.jar: TITLE, the PLI_FETCH path, the program's directory, the current directory */
    static java.util.List<java.io.File> fetchPath(String title) {
        java.util.List<java.io.File> l = new java.util.ArrayList<>();
        if (title != null && !title.trim().isEmpty()) l.add(new java.io.File(title.trim()));
        String env = env("PLI_FETCH");
        if (env != null) for (String d : env.split(java.io.File.pathSeparator)) if (!d.isEmpty()) l.add(new java.io.File(d));
        try {
            if (RT.prog != null && RT.prog.getProtectionDomain().getCodeSource() != null) {
                java.io.File f = new java.io.File(RT.prog.getProtectionDomain().getCodeSource().getLocation().toURI());
                l.add(f.isDirectory() ? f : f.getAbsoluteFile().getParentFile());
            }
        } catch (Exception e) {
            // no program location
        }
        l.add(new java.io.File("."));
        return l;
    }

    /** FETCH name: load the external procedure name from NAME.jar (made with plic -c) */
    public static synchronized void fetch(String name, String cls, String title) {
        if (fetched.containsKey(name)) return;
        java.io.File jar = null;
        java.util.List<java.io.File> path = fetchPath(title);
        for (java.io.File d : path) {
            java.io.File[] cands = d.isFile() ? new java.io.File[] {d}
                    : new java.io.File[] {new java.io.File(d, name + ".jar"), new java.io.File(d, name.toLowerCase() + ".jar")};
            for (java.io.File c : cands) if (c.isFile()) {
                jar = c;
                break;
            }
            if (jar != null) break;
        }
        if (jar == null) {
            StringBuilder sb = new StringBuilder();
            for (java.io.File d : path) sb.append(sb.length() == 0 ? "" : ", ").append(d.getPath());
            throw RT.signal("ERROR", "FETCH " + name + ": " + name + ".jar was not found (looked in " + sb + ")");
        }
        try {
            java.net.URLClassLoader cl = new java.net.URLClassLoader(new java.net.URL[] {jar.toURI().toURL()}, RTX.class.getClassLoader());
            Class<?> k = Class.forName(cls, true, cl);
            fetched.put(name, k);
            loaders.put(name, cl);
        } catch (ClassNotFoundException e) {
            throw RT.signal("ERROR", "FETCH " + name + ": " + jar + " does not contain procedure " + name);
        } catch (java.net.MalformedURLException e) {
            throw RT.signal("ERROR", "FETCH " + name + ": " + e.getMessage());
        }
    }

    /** a call of a FETCHed procedure: its entry (fetched now if it has not been, or was released) */
    public static Object fetchEntry(String name, String cls, String method) {
        Class<?> k = fetched.get(name);
        if (k == null) {
            fetch(name, cls, null);
            k = fetched.get(name);
        }
        return new Entry(k, method, new Object[0], name);
    }

    /** RELEASE name: the next call fetches it again */
    public static synchronized void release(String name) {
        fetched.remove(name);
        java.net.URLClassLoader cl = loaders.remove(name);
        if (cl != null) {
            try {
                cl.close();
            } catch (java.io.IOException e) {
                // ignore
            }
        }
    }

    // ------------------------------------------------------------ dates (DAYS, SECS, ...)

    /** Lilian day 1 is 15 October 1582 */
    private static final long LILIAN0 = java.time.LocalDate.of(1582, 10, 14).toEpochDay();
    private static final String FULL = "YYYYMMDDHHMISS999";
    private static final String[] MONTHS = {"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};
    /** the pattern parts, longest first */
    private static final String[] PARTS = {"YYYY", "MMM", "Mmm", "DDD", "999999", "999", "YY", "MM", "DD", "HH", "MI", "SS", "99", "9"};

    private static String part(String pat, int i) {
        for (String p : PARTS) if (pat.startsWith(p, i)) return p;
        return null;
    }

    /** DATETIME(pattern): now, in the pattern */
    public static String datetimePattern(String pat) {
        return format(java.time.LocalDateTime.now(), pat);
    }

    static String format(java.time.LocalDateTime t, String pat) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pat.length();) {
            String p = part(pat, i);
            if (p == null) {
                sb.append(pat.charAt(i++));
                continue;
            }
            i += p.length();
            String m = MONTHS[t.getMonthValue() - 1];
            switch (p) {
                case "YYYY": sb.append(String.format("%04d", t.getYear())); break;
                case "YY": sb.append(String.format("%02d", t.getYear() % 100)); break;
                case "MMM": sb.append(m); break;
                case "Mmm": sb.append(m.charAt(0)).append(m.substring(1).toLowerCase(java.util.Locale.ROOT)); break;
                case "MM": sb.append(String.format("%02d", t.getMonthValue())); break;
                case "DDD": sb.append(String.format("%03d", t.getDayOfYear())); break;
                case "DD": sb.append(String.format("%02d", t.getDayOfMonth())); break;
                case "HH": sb.append(String.format("%02d", t.getHour())); break;
                case "MI": sb.append(String.format("%02d", t.getMinute())); break;
                case "SS": sb.append(String.format("%02d", t.getSecond())); break;
                case "999999": sb.append(String.format("%06d", t.getNano() / 1_000)); break;
                case "999": sb.append(String.format("%03d", t.getNano() / 1_000_000)); break;
                case "99": sb.append(String.format("%02d", t.getNano() / 10_000_000)); break;
                default: sb.append(t.getNano() / 100_000_000); break;
            }
        }
        return sb.toString();
    }

    /** the first year of the default century window (the WINDOW compiler option of IBM PL/I) */
    static final int WINDOW = 1950;

    /** the first year of the window w: a year, or (if negative) that many years before this one */
    static int windowStart(long w, boolean given) {
        if (!given) return WINDOW;
        if (w < 0) return java.time.LocalDate.now().getYear() + (int) w;
        return (int) w;
    }

    /** the date and time in s, read by the pattern (CONVERSION if it does not fit) */
    static java.time.LocalDateTime parse(String s, String pat) {
        return parse(s, pat, WINDOW);
    }

    static java.time.LocalDateTime parse(String s, String pat, int window) {
        java.time.LocalDateTime t = tryParse(s, pat, window, false);
        if (t == null) throw RT.signal("CONVERSION", "'" + s + "' is not a valid date and time for the pattern '" + pat + "'");
        return t;
    }

    /**
     * s read by the pattern, with two-digit years in the 100 years from window; null if it does not fit.
     * strict (VALIDDATE): the other characters must match the pattern's, and nothing may be left over.
     */
    static java.time.LocalDateTime tryParse(String s, String pat, int window, boolean strict) {
        int y = 1, mo = 1, d = 1, doy = -1, h = 0, mi = 0, se = 0, k = 0;
        long ns = 0;
        if (strict && s.length() > pat.length()) s = ltrimBlanks(s, pat.length());
        if (strict && s.length() != pat.length()) return null;
        try {
            for (int i = 0; i < pat.length();) {
                String p = part(pat, i);
                if (p == null) {
                    if (strict && (k >= s.length() || s.charAt(k) != pat.charAt(i))) return null;
                    i++;
                    k++;
                    continue;
                }
                i += p.length();
                String f = s.substring(k, Math.min(s.length(), k + p.length()));
                k += p.length();
                if (f.isEmpty()) {
                    // a shorter value: the time of day may be left out, the date may not
                    if (p.startsWith("Y") || p.startsWith("M") && !p.equals("MI") || p.startsWith("D")) throw new NumberFormatException(p);
                    break;
                }
                switch (p) {
                    case "MMM": case "Mmm": {
                        mo = java.util.Arrays.asList(MONTHS).indexOf(f.toUpperCase(java.util.Locale.ROOT)) + 1;
                        if (mo == 0) throw new NumberFormatException(f);
                        break;
                    }
                    default: {
                        if (strict && !f.chars().allMatch(Character::isDigit)) return null;
                        int v = Integer.parseInt(f.trim());
                        switch (p) {
                            case "YYYY": y = v; break;
                            case "YY": {
                                // the year of the window that ends in these two digits
                                y = window / 100 * 100 + v;
                                if (y < window) y += 100;
                                break;
                            }
                            case "MM": mo = v; break;
                            case "DDD": doy = v; break;
                            case "DD": d = v; break;
                            case "HH": h = v; break;
                            case "MI": mi = v; break;
                            case "SS": se = v; break;
                            case "999999": ns = v * 1_000L; break;
                            case "999": ns = v * 1_000_000L; break;
                            case "99": ns = v * 10_000_000L; break;
                            default: ns = v * 100_000_000L; break;
                        }
                    }
                }
            }
            java.time.LocalDate date = doy > 0 ? java.time.LocalDate.ofYearDay(y, doy) : java.time.LocalDate.of(y, mo, d);
            if (doy > 0 && date.getYear() != y) return null;
            return date.atTime(h, mi, se, (int) ns);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** s without leading blanks, down to n characters (a date longer than its pattern) */
    private static String ltrimBlanks(String s, int n) {
        int a = 0;
        while (s.length() - a > n && s.charAt(a) == ' ') a++;
        return s.substring(a);
    }

    /** DAYS(d, p, w) and SECS(d, p, w): with a century window */
    public static long daysW(String s, String pat, long w, boolean given) {
        java.time.LocalDateTime t = parse(s, pat == null ? FULL : pat, windowStart(w, given));
        return t.toLocalDate().toEpochDay() - LILIAN0;
    }

    public static double secsW(String s, String pat, long w, boolean given) {
        java.time.LocalDateTime t = parse(s, pat == null ? FULL : pat, windowStart(w, given));
        return (t.toLocalDate().toEpochDay() - LILIAN0) * 86400.0 + t.toLocalTime().toNanoOfDay() / 1e9;
    }

    /** VALIDDATE(d [, p [, w]]): '1'B if d is a date of the pattern */
    public static String validdate(String s, String pat, long w, boolean given) {
        return tryParse(s, pat == null ? FULL : pat, windowStart(w, given), true) != null ? "1" : "0";
    }

    /** REPATTERN(d, p [, q [, w]]): the date d, of pattern q, in the pattern p */
    public static String repattern(String s, String to, String from, long w, boolean given) {
        if (from == null) {
            switch (s.length()) {
                case 17: from = "YYYYMMDDHHMISS999"; break;
                case 20: from = "YYYYMMDDHHMISS999999"; break;
                case 26: from = "YYYY-MM-DD-HH.MI.SS.999999"; break;
                default:
                    throw RT.signal("ERROR", "REPATTERN: with no source pattern, the date must have 17, 20 or 26 characters"
                            + " (it has " + s.length() + ")");
            }
        }
        int start = windowStart(w, given);
        if (s.length() > from.length()) s = ltrimBlanks(s, from.length());
        java.time.LocalDateTime t = parse(s, from, start);
        if (to.contains("YY") && !to.contains("YYYY") && (t.getYear() < start || t.getYear() > start + 99))
            throw RT.signal("ERROR", "REPATTERN: the year " + t.getYear() + " is outside the century window " + start + "-"
                    + (start + 99) + ", so the pattern '" + to + "' cannot show it");
        return format(t, to);
    }

    public static String y4date(String s, long w, boolean given) { return repattern(s, "YYYYMMDD", "YYMMDD", w, given); }

    public static String y4year(String s, long w, boolean given) { return repattern(s, "YYYY", "YY", w, given); }

    public static String y4julian(String s, long w, boolean given) { return repattern(s, "YYYYDDD", "YYDDD", w, given); }

    /** SECSTODAYS(s): the day number of a number of seconds */
    public static long secsToDays(double secs) {
        return (long) Math.floor(secs / 86400);
    }

    // ------------------------------------------------------------------ more strings

    /** SCRUBOUT(x, f [, n]): x without the characters of f, from position n on */
    public static String scrubout(String x, String f, long n) {
        if (n < 1 || n > x.length() + 1) {
            if (!Conds.disabled("STRINGRANGE")) throw RT.signal("STRINGRANGE", "SCRUBOUT: position " + n + " is outside the string");
            return "";
        }
        StringBuilder sb = new StringBuilder(x.substring(0, (int) n - 1));
        for (int i = (int) n - 1; i < x.length(); i++) if (f.indexOf(x.charAt(i)) < 0) sb.append(x.charAt(i));
        return sb.toString();
    }

    /** REPLACEBY2(x, y, z): each character of x that is in z becomes the two characters of y at its place */
    public static String replaceby2(String x, String y, String z) {
        if (y.length() != 2 * z.length())
            throw RT.signal("ERROR", "REPLACEBY2: the second argument must be twice as long as the third (their lengths are "
                    + y.length() + " and " + z.length() + ")");
        StringBuilder sb = new StringBuilder(x.length());
        for (int i = 0; i < x.length(); i++) {
            int k = z.indexOf(x.charAt(i));
            if (k < 0) sb.append(x.charAt(i));
            else sb.append(y, 2 * k, 2 * k + 2);
        }
        return sb.toString();
    }

    /** SUBTO(x, y, z): the characters from position y to position z */
    public static String subto(String x, long y, long z) {
        return RT.substr(x, y, z - y + 1);
    }

    /** UTF8(x): the UTF-8 encoding of x, one character per byte */
    public static String utf8(String x) {
        return new String(x.getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    public static long raise2(long x, long n) { return n < 0 || n > 63 ? 0 : x << n; }

    public static long lower2(long x, long n) { return n < 0 ? 0 : x >> Math.min(n, 63); }

    /** ONSUBCODE(): more about the current condition (0 if nothing) */
    public static long onsubcode() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null ? 0 : ci.subcode;
    }

    /** ONWCHAR() and ONWSOURCE(): as ONCHAR and ONSOURCE, but a blank or a null string out of context */
    public static String onwchar() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null || !ci.cond.equals("CONVERSION") || ci.onchar.isEmpty() ? " " : ci.onchar;
    }

    public static String onwsource() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null || !ci.cond.equals("CONVERSION") ? "" : ci.onsource;
    }

    // ------------------------------------------------------------------ storage by bytes

    /** UNALLOCATED(p): '1'B unless p is storage that ALLOCATE (or NEW) gave and FREE has not freed */
    public static String unallocated(Object p) {
        return p instanceof Rec && !((Rec) p).view && !((Rec) p).freed ? "0" : "1";
    }

    /** HEXIMAGE(p, n [, z]): the n bytes at p in hexadecimal, with z between groups of 4 bytes */
    public static String heximage(Object p, long n, String sep) {
        byte[] b = Views.read(p, n, "HEXIMAGE");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length; i++) {
            if (i > 0 && i % 4 == 0 && sep != null && !sep.isEmpty()) sb.append(sep.charAt(0));
            sb.append("0123456789ABCDEF".charAt((b[i] >> 4) & 15)).append("0123456789ABCDEF".charAt(b[i] & 15));
        }
        return sb.toString();
    }

    /** COMPARE(p, q, n): the n bytes at p and q compared: negative, 0 or positive */
    public static long compare(Object p, Object q, long n) {
        byte[] a = Views.read(p, n, "COMPARE"), b = Views.read(q, n, "COMPARE");
        return Integer.signum(java.util.Arrays.compareUnsigned(a, b));
    }

    /** PLIMOVE(x, y, n) (and PLIOVER): the n bytes at y copied to x */
    public static void plimove(Object to, Object from, long n) {
        Views.write(to, Views.read(from, n, "PLIMOVE"), "PLIMOVE");
    }

    /** PLIFILL(x, c, n): n copies of the byte c at x */
    public static void plifill(Object to, String c, long n) {
        byte[] b = new byte[(int) Math.max(n, 0)];
        java.util.Arrays.fill(b, (byte) CharMap.rep.toByte(c.isEmpty() ? ' ' : c.charAt(0)));
        Views.write(to, b, "PLIFILL");
    }

    /** PLIDUMP(options, title): the title and the procedures that are active, innermost first (the options are not used) */
    public static void plidump(String options, String title) {
        RT.dump(title);
    }

    /** DAYS(): today; DAYS(s [, pattern]): the Lilian day number of a date */
    public static long days(String s, String pat) {
        java.time.LocalDateTime t = s == null ? java.time.LocalDateTime.now() : parse(s, pat == null ? FULL : pat);
        return t.toLocalDate().toEpochDay() - LILIAN0;
    }

    /** SECS(): now; SECS(s [, pattern]): seconds since 14 October 1582, 00:00 */
    public static double secs(String s, String pat) {
        java.time.LocalDateTime t = s == null ? java.time.LocalDateTime.now() : parse(s, pat == null ? FULL : pat);
        return (t.toLocalDate().toEpochDay() - LILIAN0) * 86400.0 + t.toLocalTime().toNanoOfDay() / 1e9;
    }

    public static String daysToDate(long days, String pat) {
        if (days < 1) throw RT.signal("ERROR", "DAYSTODATE(" + days + "): a Lilian day number starts at 1 (15 October 1582)");
        return format(java.time.LocalDate.ofEpochDay(days + LILIAN0).atStartOfDay(), pat == null ? "YYYYMMDD" : pat);
    }

    public static String secsToDate(double secs, String pat) {
        if (secs < 86400) throw RT.signal("ERROR", "SECSTODATE(" + secs + "): seconds start at 15 October 1582 (86400)");
        long whole = (long) Math.floor(secs);
        java.time.LocalDateTime t = java.time.LocalDate.ofEpochDay(Math.floorDiv(whole, 86400) + LILIAN0).atStartOfDay()
                .plusNanos(Math.floorMod(whole, 86400) * 1_000_000_000L + Math.round((secs - whole) * 1000) * 1_000_000L);
        return format(t, pat == null ? FULL : pat);
    }

    /** WEEKDAY(days): 1 for Sunday ... 7 for Saturday */
    public static long weekday(long days) {
        return Math.floorMod(days + 4, 7) + 1;
    }

    // ------------------------------------------------------------ GAMMA, LOGGAMMA, ERF, ERFC

    private static final double[] LANCZOS = {0.99999999999980993, 676.5203681218851, -1259.1392167224028,
        771.32342877765313, -176.61502916214059, 12.507343278686905, -0.13857109526572012,
        9.9843695780195716e-6, 1.5056327351493116e-7};

    public static double gamma(double x) {
        if (x == Math.rint(x) && x <= 0) throw RT.signal("ERROR", "GAMMA(" + x + "): not defined for 0 and negative integers");
        if (x < 0.5) return Math.PI / (Math.sin(Math.PI * x) * gamma(1 - x));
        if (x == Math.rint(x) && x <= 171) {
            double f = 1;
            for (int i = 2; i < x; i++) f *= i;
            return f;
        }
        return Math.exp(loggamma(x));
    }

    public static double loggamma(double x) {
        if (x <= 0) throw RT.signal("ERROR", "LOGGAMMA(" + x + "): the argument must be positive");
        if (x < 0.5) return Math.log(Math.PI / Math.abs(Math.sin(Math.PI * x))) - loggamma(1 - x);
        x -= 1;
        double a = LANCZOS[0], t = x + 7.5;
        for (int i = 1; i < 9; i++) a += LANCZOS[i] / (x + i);
        return 0.5 * Math.log(2 * Math.PI) + (x + 0.5) * Math.log(t) - t + Math.log(a);
    }

    public static double erf(double x) {
        if (x < 0) return -erf(-x);
        if (x > 3) return 1 - erfc(x);
        // the Taylor series: 2/sqrt(pi) * sum (-1)^n x^(2n+1) / (n! (2n+1))
        double sum = 0, term = x;
        for (int n = 0; n < 200; n++) {
            double add = term / (2 * n + 1);
            sum += add;
            if (Math.abs(add) < 1e-17 * Math.abs(sum)) break;
            term *= -x * x / (n + 1);
        }
        return 2 / Math.sqrt(Math.PI) * sum;
    }

    public static double erfc(double x) {
        if (x < 3) return 1 - erf(x);
        // erfc(x) = exp(-x*x)/sqrt(pi) / (x + (1/2)/(x + 1/(x + (3/2)/(x + 2/(x + ...))))), by Lentz's method
        double tiny = 1e-300, f = x, c = x, d = 0;
        for (int n = 1; n < 500; n++) {
            double an = n / 2.0;
            d = x + an * d;
            if (Math.abs(d) < tiny) d = tiny;
            c = x + an / c;
            if (Math.abs(c) < tiny) c = tiny;
            d = 1 / d;
            double delta = c * d;
            f *= delta;
            if (Math.abs(delta - 1) < 1e-16) break;
        }
        return Math.exp(-x * x) / Math.sqrt(Math.PI) / f;
    }

    // ============================================================ more IBM built-ins

    private static RuntimeException strRangeOr(String msg) {
        return RT.signal("STRINGRANGE", msg);
    }

    /** VERIFYR(x, y [, n]): the position of the last character of x, from n leftwards, that is not in y; 0 if none */
    public static long verifyr(String x, String y) { return verifyr(x, y, x.length()); }

    public static long verifyr(String x, String y, long n) {
        if (n < 0 || n > x.length()) {
            if (!Conds.disabled("STRINGRANGE")) throw strRangeOr("VERIFYR: position " + n + " is outside the string (length " + x.length() + ")");
            n = Math.max(0, Math.min(n, x.length()));
        }
        for (int i = (int) n - 1; i >= 0; i--) if (y.indexOf(x.charAt(i)) < 0) return i + 1;
        return 0;
    }

    /** REPLACE(x, f, t [, n [, i]]): x with f replaced by t, from position n on, i times (0: every time) */
    public static String replace(String x, String f, String t) { return replace(x, f, t, 1, 1); }

    public static String replace(String x, String f, String t, long n) { return replace(x, f, t, n, 1); }

    public static String replace(String x, String f, String t, long n, long times) {
        if (n < 1 || n > x.length()) {
            if (!Conds.disabled("STRINGRANGE")) throw strRangeOr("REPLACE: position " + n + " is outside the string (length " + x.length() + ")");
            return "";
        }
        if (times < 0) throw RT.signal("ERROR", "REPLACE: the number of replacements is negative (" + times + ")");
        if (f.isEmpty()) return x;
        StringBuilder sb = new StringBuilder(x.substring(0, (int) n - 1));
        int at = (int) n - 1;
        long done = 0;
        while (times == 0 || done < times) {
            int k = x.indexOf(f, at);
            if (k < 0) break;
            sb.append(x, at, k).append(t);
            at = k + f.length();
            done++;
        }
        return sb.append(x, at, x.length()).toString();
    }

    /** COLLAPSE(x, y [, n]): from position n on, each run of the character y made one, and y trimmed from both ends */
    public static String collapse(String x, String y) { return squash(x, y, 1, true, "COLLAPSE"); }

    public static String collapse(String x, String y, long n) { return squash(x, y, n, true, "COLLAPSE"); }

    /** SQUEEZE(x, y [, n]): from position n on, each run of the character y made one */
    public static String squeeze(String x, String y) { return squash(x, y, 1, false, "SQUEEZE"); }

    public static String squeeze(String x, String y, long n) { return squash(x, y, n, false, "SQUEEZE"); }

    private static String squash(String x, String y, long n, boolean trim, String fn) {
        if (y.length() != 1) throw RT.signal("ERROR", fn + ": the second argument must be a single character, not '" + y + "'");
        char c = y.charAt(0);
        if (n < 1) n = 1;
        if (n > x.length()) return x;
        StringBuilder sb = new StringBuilder(x.substring(0, (int) n - 1));
        int start = sb.length();
        boolean prev = false;
        for (int i = (int) n - 1; i < x.length(); i++) {
            char ch = x.charAt(i);
            if (ch == c) {
                if (prev || trim && sb.length() == start) continue;
                prev = true;
            } else {
                prev = false;
            }
            sb.append(ch);
        }
        if (trim && sb.length() > start && sb.charAt(sb.length() - 1) == c) sb.setLength(sb.length() - 1);
        return sb.toString();
    }

    /** UNHEX(x [, c]): the characters whose bytes HEX(y [, c]) gives as x */
    public static String unhex(String x) { return unhex(x, null); }

    public static String unhex(String x, String sep) {
        StringBuilder h = new StringBuilder(x.length());
        for (int i = 0; i < x.length(); i++) {
            if (sep != null && !sep.isEmpty() && i % 9 == 8) {
                if (x.charAt(i) != sep.charAt(0))
                    throw RT.signal("CONVERSION", "UNHEX: '" + x + "' has no separator '" + sep.charAt(0) + "' at position " + (i + 1));
                continue;
            }
            h.append(x.charAt(i));
        }
        if (h.length() % 2 != 0) throw RT.signal("CONVERSION", "UNHEX: '" + x + "' has an odd number of hexadecimal digits");
        StringBuilder sb = new StringBuilder(h.length() / 2);
        CharMap m = CharMap.rep;
        for (int i = 0; i < h.length(); i += 2) {
            int hi = Character.digit(h.charAt(i), 16), lo = Character.digit(h.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) throw RT.signal("CONVERSION", "UNHEX: '" + x + "' contains a character that is not a hexadecimal digit");
            sb.append(m.toChar(hi * 16 + lo));
        }
        return sb.toString();
    }

    public static String upperAscii(String x) { return mapCase(x, false, true); }

    public static String lowerAscii(String x) { return mapCase(x, false, false); }

    /** UPPERLATIN1, LOWERLATIN1: the Latin-1 letters too (but not y with diaeresis or sharp s, which have no pair here) */
    public static String upperLatin1(String x) { return mapCase(x, true, true); }

    public static String lowerLatin1(String x) { return mapCase(x, true, false); }

    private static String mapCase(String x, boolean latin1, boolean upper) {
        char[] c = x.toCharArray();
        for (int i = 0; i < c.length; i++) {
            char ch = c[i];
            if (upper) {
                if (ch >= 'a' && ch <= 'z' || latin1 && ch >= 'à' && ch <= 'þ' && ch != '÷') c[i] = (char) (ch - 32);
            } else {
                if (ch >= 'A' && ch <= 'Z' || latin1 && ch >= 'À' && ch <= 'Þ' && ch != '×') c[i] = (char) (ch + 32);
            }
        }
        return new String(c);
    }

    private static final java.util.concurrent.atomic.AtomicLong UUIDS = new java.util.concurrent.atomic.AtomicLong();

    /** UUID: a version 5 UUID (RFC 4122), from this machine, process and time */
    public static String uuid() {
        try {
            java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-1");
            // the URL namespace of RFC 4122
            sha.update(new byte[] {0x6b, (byte) 0xa7, (byte) 0xb8, 0x11, (byte) 0x9d, (byte) 0xad, 0x11, (byte) 0xd1,
                (byte) 0x80, (byte) 0xb4, 0x00, (byte) 0xc0, 0x4f, (byte) 0xd4, 0x30, (byte) 0xc8});
            String host;
            try {
                host = java.net.InetAddress.getLocalHost().getHostName();
            } catch (Exception e) {
                host = "localhost";
            }
            String name = Runtime.getRuntime().availableProcessors() + "/" + host + "/" + Runtime.getRuntime().maxMemory() + "/"
                    + System.currentTimeMillis() + "/" + System.nanoTime() + "/" + ProcessHandle.current().pid() + "/" + UUIDS.incrementAndGet();
            byte[] h = sha.digest(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            h[6] = (byte) (h[6] & 0x0f | 0x50);
            h[8] = (byte) (h[8] & 0x3f | 0x80);
            long hi = 0, lo = 0;
            for (int i = 0; i < 8; i++) hi = hi << 8 | (h[i] & 0xFF);
            for (int i = 8; i < 16; i++) lo = lo << 8 | (h[i] & 0xFF);
            return new java.util.UUID(hi, lo).toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return uuid4();
        }
    }

    /** UUID4: a random (version 4) UUID */
    public static String uuid4() { return java.util.UUID.randomUUID().toString(); }

    public static String mainName() { return RT.mainName; }

    /** CODEPAGE: the code page characters are held in (819, ISO-8859-1, unless DEFAULT(EBCDIC) gives another) */
    public static long codePage() { return CharMap.rep.ascii() ? 819 : CharMap.repPage; }

    // ----------------------------------------------- buffers (pointer and length)

    private static byte[] source(Object q, long n, String fn) {
        if (n < 0) throw RT.signal("ERROR", fn + ": the length of the source is negative (" + n + ")");
        return n == 0 ? new byte[0] : Views.read(q, n, fn);
    }

    /** the bytes written to the buffer p of m bytes: their number; the number needed if p is NULL; -1 if m is too small */
    private static long target(Object p, long m, byte[] b, String fn) {
        if (p == null) return b.length;
        if (b.length > m) return -1;
        if (b.length > 0) Views.write(p, b, fn);
        return b.length;
    }

    /** BASE64ENCODE(p, m, q, n): the n bytes at q in base 64, as text of the program's code page */
    public static long base64Encode(Object p, long m, Object q, long n) {
        byte[] src = source(q, n, "BASE64ENCODE");
        return target(p, m, CharMap.rep.bytes(java.util.Base64.getEncoder().encodeToString(src)), "BASE64ENCODE");
    }

    public static long base64Decode(Object p, long m, Object q, long n) {
        byte[] src = source(q, n, "BASE64DECODE");
        byte[] out;
        try {
            out = java.util.Base64.getMimeDecoder().decode(CharMap.rep.chars(src, 0, src.length).trim());
        } catch (IllegalArgumentException e) {
            throw RT.signal("CONVERSION", "BASE64DECODE: the source is not base 64 text (" + e.getMessage() + ")");
        }
        return target(p, m, out, "BASE64DECODE");
    }

    /** HEXDECODE(p, m, q, n): the bytes whose hexadecimal digits are the n characters at q */
    public static long hexDecode(Object p, long m, Object q, long n) {
        byte[] src = source(q, n, "HEXDECODE");
        String h = CharMap.rep.chars(src, 0, src.length);
        if (h.length() % 2 != 0) throw RT.signal("CONVERSION", "HEXDECODE: the source has an odd number of hexadecimal digits");
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(h.charAt(2 * i), 16), lo = Character.digit(h.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) throw RT.signal("CONVERSION", "HEXDECODE: the source contains a character that is not a hexadecimal digit");
            out[i] = (byte) (hi * 16 + lo);
        }
        return target(p, m, out, "HEXDECODE");
    }

    /** the EBCDIC of PLIASCII and PLIEBCDIC: that of DEFAULT(EBCDIC), else code page 037 */
    private static CharMap ebcdic() { return CharMap.rep.ascii() ? CharMap.EBCDIC037 : CharMap.rep; }

    /** PLIASCII(x, y, z): the z bytes of EBCDIC at y, as ASCII at x */
    public static void pliAscii(Object x, Object y, long z) {
        byte[] b = source(y, z, "PLIASCII");
        if (b.length > 0) Views.write(x, CharMap.translate(b, ebcdic(), CharMap.ASCII), "PLIASCII");
    }

    public static void pliEbcdic(Object x, Object y, long z) {
        byte[] b = source(y, z, "PLIEBCDIC");
        if (b.length > 0) Views.write(x, CharMap.translate(b, CharMap.ASCII, ebcdic()), "PLIEBCDIC");
    }

    // ----------------------------------------------- floating point

    private static String bit(boolean b) { return b ? "1" : "0"; }

    public static String isNan(double x) { return bit(Double.isNaN(x)); }

    public static String isInf(double x) { return bit(Double.isInfinite(x)); }

    public static String isFinite(double x) { return bit(Double.isFinite(x)); }

    public static String isNormal(double x) { return bit(Double.isFinite(x) && Math.abs(x) >= Double.MIN_NORMAL); }

    public static String isZero(double x) { return bit(x == 0); }

    /** EXPONENT(x): e with radix**(e-1) <= ABS(x) < radix**e (radix 2, or 16 with DEFAULT(HEXADEC)); 0 for 0 */
    public static long exponent(double x) {
        if (x == 0 || !Double.isFinite(x)) return 0;
        int e = Math.getExponent(x);
        if (e < Double.MIN_EXPONENT) e = Math.getExponent(x * 0x1p54) - 54; // subnormal
        return PFile.hexadec ? Math.floorDiv(e, 4) + 1 : e + 1;
    }

    public static double pred(double x, boolean shortF) { return nearest(shortF ? Math.nextDown((float) x) : Math.nextDown(x), "PRED"); }

    public static double succ(double x, boolean shortF) { return nearest(shortF ? Math.nextUp((float) x) : Math.nextUp(x), "SUCC"); }

    private static double nearest(double r, String fn) {
        if (Double.isInfinite(r)) throw RT.signal("OVERFLOW", fn + ": there is no such FLOAT value");
        // no subnormal numbers: PRED(TINY(x)) is 0
        return Math.abs(r) < Double.MIN_NORMAL && Math.abs(r) < Float.MIN_NORMAL ? 0 * Math.signum(r) : r;
    }

    public static long roundEvenL(long v, long n) {
        if (n >= 0) return v;
        return BigDecimal.valueOf(v).setScale((int) n, RoundingMode.HALF_EVEN).longValue();
    }

    public static double roundEvenD(double v, long n) {
        if (!Double.isFinite(v)) return v;
        return new BigDecimal(v).setScale((int) n, RoundingMode.HALF_EVEN).doubleValue();
    }

    public static BigDecimal roundEvenB(BigDecimal v, long n) {
        BigDecimal r = v.setScale((int) n, RoundingMode.HALF_EVEN);
        return n < 0 ? r.setScale(0) : r;
    }

    /** POPCNT(x): in each byte of x (bits of them), the number of its bits that are 1 */
    public static long popcnt(long v, int bits, boolean unsigned) {
        long u = bits >= 64 ? v : v & ((1L << bits) - 1);
        long r = 0;
        for (int i = 0; i < bits / 8; i++) r |= (long) Long.bitCount(u >>> (8 * i) & 0xFF) << (8 * i);
        return r;
    }

    /** ICLZ(x): the number of leading zero bits of x, as an integer of that many bits */
    public static long iclz(long v, int bits, boolean unsigned) {
        long u = bits >= 64 ? v : v & ((1L << bits) - 1);
        return Long.numberOfLeadingZeros(u) - (64 - bits);
    }

    // ----------------------------------------------- dates and times in microseconds

    private static final String TS = "YYYY-MM-DD-HH.MI.SS.999999";
    private static final long DAY_US = 86_400_000_000L;

    private static long micros(java.time.LocalDateTime t) {
        return (t.toLocalDate().toEpochDay() - LILIAN0) * DAY_US + t.toLocalTime().toNanoOfDay() / 1000;
    }

    private static java.time.LocalDateTime ofMicros(long m) {
        return java.time.LocalDate.ofEpochDay(Math.floorDiv(m, DAY_US) + LILIAN0).atStartOfDay()
                .plusNanos(Math.floorMod(m, DAY_US) * 1000);
    }

    private static java.time.LocalDateTime utcNow() { return java.time.LocalDateTime.now(java.time.ZoneOffset.UTC); }

    /** TIMESTAMP(): now, as 'YYYY-MM-DD-HH.MI.SS.999999' */
    public static String timestamp() { return format(java.time.LocalDateTime.now(), TS); }

    /** UTCDATETIME(): Coordinated Universal Time, as 'YYYYMMDDHHMISS999' */
    public static String utcDatetime() { return format(utcNow(), FULL); }

    public static double utcSecs() { return micros(utcNow()) / 1e6; }

    public static long utcMicrosecs() { return micros(utcNow()); }

    /** MICROSECS([d [, p [, w]]]): microseconds since 14 October 1582, 00:00 (Lilian), of now or of d in pattern p */
    public static long microsecs() { return micros(java.time.LocalDateTime.now()); }

    public static long microsecs(String d) { return micros(parse(d, TS)); }

    public static long microsecs(String d, String p) { return micros(parse(d, p)); }

    public static long microsecs(String d, String p, long w) { return micros(parse(d, p, windowStart(w, true))); }

    public static String microsecsToDate(long m) { return microsecsToDate(m, TS); }

    public static String microsecsToDate(long m, String p) {
        if (m < DAY_US) throw RT.signal("ERROR", "MICROSECSTODATE(" + m + "): microseconds start at 15 October 1582 (" + DAY_US + ")");
        return format(ofMicros(m), p);
    }

    public static String microsecsToDate(long m, String p, long w) {
        String r = microsecsToDate(m, p);
        int start = windowStart(w, true), y = ofMicros(m).getYear();
        if (p.contains("YY") && !p.contains("YYYY") && (y < start || y > start + 99))
            throw RT.signal("ERROR", "MICROSECSTODATE: the year " + y + " is outside the century window " + start + "-" + (start + 99));
        return r;
    }

    public static long microsecsToDays(long x) { return x / DAY_US; }

    public static long daysToMicrosecs(long x) { return x * DAY_US; }

    /** MAXDATE(p), MINDATE(p): the latest and earliest dates of the pattern */
    public static String maxDate(String p) { return format(java.time.LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000), p); }

    public static String minDate(String p) { return format(java.time.LocalDateTime.of(1582, 10, 14, 0, 0), p); }

    /** JULIANTOSMF(d): the date 'YYYYDDD' in SMF's format, four bytes of packed decimal: 0cyydddF (c: the century from 1900) */
    public static String julianToSmf(String d) {
        if (!d.matches("\\d{7}")) throw RT.signal("CONVERSION", "JULIANTOSMF: '" + d + "' is not a date in the pattern YYYYDDD");
        int c = Integer.parseInt(d.substring(0, 2)) - 19;
        if (c < 0 || c > 9) throw RT.signal("ERROR", "JULIANTOSMF: the year of '" + d + "' cannot be held in SMF's format (1900-2899)");
        int[] n = new int[7];
        for (int i = 0; i < 7; i++) n[i] = d.charAt(i) - '0';
        CharMap m = CharMap.rep;
        return new String(new char[] {m.toChar(c), m.toChar(n[2] << 4 | n[3]), m.toChar(n[4] << 4 | n[5]), m.toChar(n[6] << 4 | 0xF)});
    }

    public static String smfToJulian(String s) {
        if (s.length() != 4) throw RT.signal("CONVERSION", "SMFTOJULIAN: an SMF date is 4 bytes, not " + s.length());
        CharMap m = CharMap.rep;
        int[] b = new int[4];
        for (int i = 0; i < 4; i++) b[i] = m.toByte(s.charAt(i));
        int[] nib = {b[0] >> 4, b[0] & 0xF, b[1] >> 4, b[1] & 0xF, b[2] >> 4, b[2] & 0xF, b[3] >> 4, b[3] & 0xF};
        for (int i = 0; i < 7; i++)
            if (nib[i] > 9 || i == 0 && nib[i] != 0)
                throw RT.signal("CONVERSION", "SMFTOJULIAN: the bytes are not an SMF date (0cyydddF)");
        if (nib[7] < 0xA) throw RT.signal("CONVERSION", "SMFTOJULIAN: the bytes are not an SMF date (0cyydddF)");
        return String.valueOf(19 + nib[1]) + nib[2] + nib[3] + nib[4] + nib[5] + nib[6];
    }

    /** STCKTODATE(x [, p]): the date of a store-clock value (bit 51 is a microsecond, from 1900-01-01 00:00) */
    public static String stckToDate(long x) { return stckToDate(x, TS); }

    public static String stckToDate(long x, String p) {
        return format(java.time.LocalDateTime.of(1900, 1, 1, 0, 0).plus(x >>> 12, java.time.temporal.ChronoUnit.MICROS), p);
    }

    // ============================================================ IBM built-ins, batch 2

    // ----------------------------------------------- MEM...: strings held in buffers

    private static String bufText(Object p, long n, String fn) {
        byte[] b = source(p, n, fn);
        return CharMap.rep.chars(b, 0, b.length);
    }

    /** MEMINDEX(p, n, x) and MEMINDEX(p, n, q, m): where x (the m bytes at q) first occurs in the n bytes at p; 0 if not */
    public static long memIndex(Object p, long n, String x) {
        if (n == 0 || x.isEmpty()) return 0;
        return bufText(p, n, "MEMINDEX").indexOf(x) + 1;
    }

    public static long memIndex(Object p, long n, String x, long m) {
        return memIndex(p, n, x.substring(0, (int) Math.max(0, Math.min(m, x.length()))));
    }

    public static long memIndex(Object p, long n, Object q, long m) {
        if (n == 0 || m <= 0) return 0;
        return memIndex(p, n, bufText(q, m, "MEMINDEX"));
    }

    public static long memSearch(Object p, long n, String x) {
        if (n == 0 || x.isEmpty()) return 0;
        String b = bufText(p, n, "MEMSEARCH");
        for (int i = 0; i < b.length(); i++) if (x.indexOf(b.charAt(i)) >= 0) return i + 1;
        return 0;
    }

    public static long memSearchr(Object p, long n, String x) {
        if (n == 0 || x.isEmpty()) return 0;
        String b = bufText(p, n, "MEMSEARCHR");
        for (int i = b.length() - 1; i >= 0; i--) if (x.indexOf(b.charAt(i)) >= 0) return i + 1;
        return 0;
    }

    public static long memVerify(Object p, long n, String x) {
        if (n == 0 || x.isEmpty()) return 0;
        String b = bufText(p, n, "MEMVERIFY");
        for (int i = 0; i < b.length(); i++) if (x.indexOf(b.charAt(i)) < 0) return i + 1;
        return 0;
    }

    public static long memVerifyr(Object p, long n, String x) {
        if (n == 0 || x.isEmpty()) return 0;
        String b = bufText(p, n, "MEMVERIFYR");
        for (int i = b.length() - 1; i >= 0; i--) if (x.indexOf(b.charAt(i)) < 0) return i + 1;
        return 0;
    }

    /** MEMCOLLAPSE(p, m, q, n, z [, i]): COLLAPSE of the n bytes at q, written to the m bytes at p (see BASE64ENCODE) */
    public static long memCollapse(Object p, long m, Object q, long n, String z) { return memCollapse(p, m, q, n, z, 1); }

    public static long memCollapse(Object p, long m, Object q, long n, String z, long i) {
        String r = squash(bufText(q, n, "MEMCOLLAPSE"), z, Math.max(i, 1), true, "MEMCOLLAPSE");
        return target(p, m, CharMap.rep.bytes(r), "MEMCOLLAPSE");
    }

    public static long memSqueeze(Object p, long m, Object q, long n, String z) { return memSqueeze(p, m, q, n, z, 1); }

    public static long memSqueeze(Object p, long m, Object q, long n, String z, long i) {
        String r = squash(bufText(q, n, "MEMSQUEEZE"), z, Math.max(i, 1), false, "MEMSQUEEZE");
        return target(p, m, CharMap.rep.bytes(r), "MEMSQUEEZE");
    }

    /** MEMREPLACE(p, m, q, n, f, x, t, y [, s [, i]]): REPLACE on buffers: the x bytes at f by the y bytes at t */
    public static long memReplace(Object p, long m, Object q, long n, Object f, long x, Object t, long y) {
        return memReplace(p, m, q, n, f, x, t, y, 1, 1);
    }

    public static long memReplace(Object p, long m, Object q, long n, Object f, long x, Object t, long y, long s) {
        return memReplace(p, m, q, n, f, x, t, y, s, 1);
    }

    public static long memReplace(Object p, long m, Object q, long n, Object f, long x, Object t, long y, long s, long i) {
        if (i < 0) throw RT.signal("ERROR", "MEMREPLACE: the number of replacements is negative (" + i + ")");
        if (s < 1 || s > n + 1) return target(p, m, new byte[0], "MEMREPLACE");
        byte[] src = source(q, n, "MEMREPLACE"), from = source(f, x, "MEMREPLACE"), to = source(t, y, "MEMREPLACE");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(src, 0, (int) s - 1);
        int at = (int) s - 1;
        long done = 0;
        while (from.length > 0 && (i == 0 || done < i)) {
            int k = indexOf(src, from, at);
            if (k < 0) break;
            out.write(src, at, k - at);
            out.write(to, 0, to.length);
            at = k + from.length;
            done++;
        }
        out.write(src, at, src.length - at);
        return target(p, m, out.toByteArray(), "MEMREPLACE");
    }

    private static int indexOf(byte[] b, byte[] x, int from) {
        outer:
        for (int i = from; i + x.length <= b.length; i++) {
            for (int j = 0; j < x.length; j++) if (b[i + j] != x[j]) continue outer;
            return i;
        }
        return -1;
    }

    /**
     * CHECKSUM(q, n): the checksum of the n bytes at q, as z/Architecture's CKSM instruction makes it: the
     * 4-byte words (the last one padded with zeros) added with the carry out of bit 0 added back in
     */
    public static long checksum(Object q, long n) {
        byte[] b = source(q, n, "CHECKSUM");
        long sum = 0;
        for (int i = 0; i < b.length; i += 4) {
            long w = 0;
            for (int j = 0; j < 4; j++) w = w << 8 | (i + j < b.length ? b[i + j] & 0xFF : 0);
            sum += w;
            if (sum > 0xFFFFFFFFL) sum = (sum & 0xFFFFFFFFL) + 1;
        }
        return sum;
    }

    // ----------------------------------------------- Unicode: UTF-8 in CHARACTER, UTF-16 in WIDECHAR

    /** the bytes of a CHARACTER string holding UTF-8 */
    private static byte[] utf8b(String x) { return CharMap.rep.bytes(x); }

    /** the length of the UTF-8 character at b[i], or 0 if it is not a valid one */
    private static int utf8Char(byte[] b, int i) {
        int c = b[i] & 0xFF, n;
        if (c < 0x80) return 1;
        if (c >= 0xC2 && c <= 0xDF) n = 2;
        else if (c >= 0xE0 && c <= 0xEF) n = 3;
        else if (c >= 0xF0 && c <= 0xF4) n = 4;
        else return 0;
        if (i + n > b.length) return 0;
        for (int k = 1; k < n; k++) if ((b[i + k] & 0xC0) != 0x80) return 0;
        int c1 = b[i + 1] & 0xFF;
        if (c == 0xE0 && c1 < 0xA0 || c == 0xED && c1 > 0x9F || c == 0xF0 && c1 < 0x90 || c == 0xF4 && c1 > 0x8F) return 0;
        return n;
    }

    /** the start (0-based) of each UTF-8 character of x; ERROR if x is not valid UTF-8 */
    private static int[] utf8Starts(String x, String fn) {
        byte[] b = utf8b(x);
        int[] st = new int[b.length + 1];
        int n = 0;
        for (int i = 0; i < b.length; ) {
            int w = utf8Char(b, i);
            if (w == 0) throw RT.signal("ERROR", fn + ": the string is not valid UTF-8 (at byte " + (i + 1) + ")");
            st[n++] = i;
            i += w;
        }
        st[n] = b.length;
        return java.util.Arrays.copyOf(st, n + 1); // the last is the end
    }

    private static void utf16Check(String x, String fn) {
        int k = uvalidW0(x);
        if (k != 0) throw RT.signal("ERROR", fn + ": the string is not valid UTF-16 (at position " + k + ")");
    }

    public static long ulength(String x) { return utf8Starts(x, "ULENGTH").length - 1; }

    public static long ulengthW(String x) {
        utf16Check(x, "ULENGTH");
        return x.codePointCount(0, x.length());
    }

    public static long ulength8(String x) { return x.length(); }

    public static long ulength8W(String x) {
        utf16Check(x, "ULENGTH8");
        return x.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    public static long ulength16(String x) { return utf8Decode(x, "ULENGTH16").length(); }

    public static long ulength16W(String x) { return x.length(); }

    public static long upos(String x, long n) {
        int[] st = utf8Starts(x, "UPOS");
        return n < 1 || n > st.length - 1 ? 0 : st[(int) n - 1] + 1;
    }

    public static long uposW(String x, long n) {
        utf16Check(x, "UPOS");
        if (n < 1 || n > x.codePointCount(0, x.length())) return 0;
        return x.offsetByCodePoints(0, (int) n - 1) + 1;
    }

    public static String usubstr(String x, long i, long j) {
        int[] st = utf8Starts(x, "USUBSTR");
        int count = st.length - 1;
        if (i < 1 || j < 0 || i + j - 1 > count)
            throw RT.signal("ERROR", "USUBSTR(x, " + i + ", " + j + "): outside the " + count + " UTF-8 characters of x");
        byte[] b = utf8b(x);
        int from = st[(int) i - 1], to = st[(int) (i + j - 1)];
        return CharMap.rep.chars(b, from, to - from);
    }

    public static String usubstrW(String x, long i, long j) {
        utf16Check(x, "USUBSTR");
        int count = x.codePointCount(0, x.length());
        if (i < 1 || j < 0 || i + j - 1 > count)
            throw RT.signal("ERROR", "USUBSTR(x, " + i + ", " + j + "): outside the " + count + " UTF-16 characters of x");
        int from = x.offsetByCodePoints(0, (int) i - 1);
        return x.substring(from, x.offsetByCodePoints(from, (int) j));
    }

    /** UVALID(x): 0 if x is valid UTF-8, else the position of the first byte that is not */
    public static long uvalid(String x) {
        byte[] b = utf8b(x);
        for (int i = 0; i < b.length; ) {
            int w = utf8Char(b, i);
            if (w == 0) return i + 1;
            i += w;
        }
        return 0;
    }

    public static long uvalidW(String x) { return uvalidW0(x); }

    private static int uvalidW0(String x) {
        for (int i = 0; i < x.length(); i++) {
            char c = x.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= x.length() || !Character.isLowSurrogate(x.charAt(i + 1))) return i + 1;
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return i + 1;
            }
        }
        return 0;
    }

    public static long uwidth(String x, long n) {
        int[] st = utf8Starts(x, "UWIDTH");
        return n < 1 || n > st.length - 1 ? 0 : st[(int) n] - st[(int) n - 1];
    }

    public static long uwidthW(String x, long n) {
        long k = uposW(x, n);
        return k == 0 ? 0 : Character.charCount(x.codePointAt((int) k - 1));
    }

    /** USUPPLEMENTARY(x): the position of the first character outside the Basic Multilingual Plane; 0 if none */
    public static long usupplementary(String x) {
        byte[] b = utf8b(x);
        for (int i = 0; i < b.length; i++) if ((b[i] & 0xF8) == 0xF0) return i + 1;
        return 0;
    }

    public static long usupplementaryW(String x) {
        for (int i = 0; i < x.length(); i++) if (Character.isHighSurrogate(x.charAt(i))) return i + 1;
        return 0;
    }

    private static String utf8Decode(String x, String fn) {
        utf8Starts(x, fn); // checks it
        return new String(utf8b(x), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** UTF8TOCHAR(x [, c]): x (UTF-8) as CHARACTER text; a character the code page lacks becomes SUB ('1A'x) */
    public static String utf8ToChar(String x) { return utf8ToChar(x, 0); }

    public static String utf8ToChar(String x, long codePage) {
        String u = utf8Decode(x, "UTF8TOCHAR");
        StringBuilder sb = new StringBuilder(u.length());
        CharMap m = CharMap.rep;
        for (int i = 0; i < u.length(); ) {
            int c = u.codePointAt(i);
            i += Character.charCount(c);
            sb.append(c <= 0xFF ? (char) c : m.toChar(m.ascii() ? 0x1A : 0x3F));
        }
        return sb.toString();
    }

    public static String utf8ToWchar(String x) { return utf8Decode(x, "UTF8TOWCHAR"); }

    /** UTF8STG(c): how many bytes the UTF-8 character starting with the byte c has; 0 if none starts so */
    public static long utf8Stg(String x) {
        if (x.isEmpty()) return 0;
        int c = utf8b(x.substring(0, 1))[0] & 0xFF;
        return c < 0x80 ? 1 : c >= 0xC2 && c <= 0xDF ? 2 : c >= 0xE0 && c <= 0xEF ? 3 : c >= 0xF0 && c <= 0xF4 ? 4 : 0;
    }

    // ----------------------------------------------- arrays: INARRAY, BINSEARCH, QUICKSORT

    private static int cmpS(String a, String b, boolean bit) { return bit ? RT.cmpBit(a, b) : RT.cmpStr(a, b); }

    private static String bit(long i) { return i > 0 ? "1" : "0"; }

    public static String inArrayL(PArr a, long x) { for (long v : a.l) if (v == x) return "1"; return "0"; }

    public static String inArrayU(PArr a, long x) { return inArrayL(a, x); }

    public static String inArrayD(PArr a, double x) { for (double v : a.d) if (v == x) return "1"; return "0"; }

    public static String inArrayB(PArr a, BigDecimal x) { for (BigDecimal v : a.b) if (v.compareTo(x) == 0) return "1"; return "0"; }

    public static String inArrayS(PArr a, String x, boolean bit) { for (String v : a.s) if (cmpS(v, x, bit) == 0) return "1"; return "0"; }

    /** BINSEARCH's elements to look at: [from, to) as indexes into the PArr's vector */
    private static int[] span(PArr a, long n, long m) {
        int lo = a.lo[0];
        if (n == Long.MIN_VALUE) n = lo;
        if (m < 0) m = lo + a.size - n;
        if (n < lo || m < 0 || n - lo + m > a.size)
            throw RT.signal("SUBSCRIPTRANGE", "BINSEARCH: elements " + n + " to " + (n + m - 1) + " are outside the array (" + lo + ":" + (lo + a.size - 1) + ")");
        return new int[] {(int) (n - lo), (int) (n - lo + m)};
    }

    private interface Cmp { int at(int i); }

    private static long search(int[] sp, Cmp c) {
        int lo = sp[0], hi = sp[1] - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int r = c.at(mid);
            if (r == 0) return mid + 1;
            if (r < 0) lo = mid + 1;
            else hi = mid - 1;
        }
        return 0;
    }

    public static long binSearchL(PArr a, long x, long n, long m) { return search(span(a, n, m), i -> Long.compare(a.l[i], x)); }

    public static long binSearchU(PArr a, long x, long n, long m) { return search(span(a, n, m), i -> Long.compareUnsigned(a.l[i], x)); }

    public static long binSearchD(PArr a, double x, long n, long m) { return search(span(a, n, m), i -> Double.compare(a.d[i], x)); }

    public static long binSearchB(PArr a, BigDecimal x, long n, long m) { return search(span(a, n, m), i -> a.b[i].compareTo(x)); }

    public static long binSearchS(PArr a, String x, boolean bit, long n, long m) { return search(span(a, n, m), i -> cmpS(a.s[i], x, bit)); }

    public static void quickSortL(PArr a) { java.util.Arrays.sort(a.l); }

    public static void quickSortU(PArr a) {
        for (int i = 0; i < a.l.length; i++) a.l[i] ^= Long.MIN_VALUE;
        java.util.Arrays.sort(a.l);
        for (int i = 0; i < a.l.length; i++) a.l[i] ^= Long.MIN_VALUE;
    }

    public static void quickSortD(PArr a) { java.util.Arrays.sort(a.d); }

    public static void quickSortB(PArr a) { java.util.Arrays.sort(a.b, BigDecimal::compareTo); }

    public static void quickSortS(PArr a, boolean bit) { java.util.Arrays.sort(a.s, (x, y) -> cmpS(x, y, bit)); }

    // ----------------------------------------------- casts

    /** ISIGNED: the bits of an integer of that many bits, as a signed integer */
    public static long isigned(long v, int bits) { return bits >= 64 ? v : v << (64 - bits) >> (64 - bits); }

    public static long iunsigned(long v, int bits) { return bits >= 64 ? v : v & ((1L << bits) - 1); }

    // ============================================================ IBM built-ins, batch 3

    // ----------------------------------------------- conditions

    /** ONLINE: the line at which the condition was raised; 0 out of an ON-unit */
    public static long onLine() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null ? 0 : ci.online;
    }

    private static final String[] CONDIDS = {"AREA", "ATTENTION", "CONDITION", "CONVERSION", "ENDFILE", "ENDPAGE", "ERROR",
        "FINISH", "FIXEDOVERFLOW", "INVALIDOP", "KEY", "NAME", "OVERFLOW", "RECORD", "SIZE", "STORAGE", "STRINGRANGE",
        "STRINGSIZE", "SUBSCRIPTRANGE", "TRANSMIT", "UNDEFINEDFILE", "UNDERFLOW", "ZERODIVIDE", "ASSERTION"};

    /** ONCONDID: the number IBM gives the condition the ON-unit is handling (condid_zerodivide is 23 ...) */
    public static long onCondId() {
        RT.CondInfo ci = RT.currentInfo();
        if (ci == null) return 0;
        String c = ci.handling != null ? ci.handling : ci.cond;
        if (c.startsWith("CONDITION")) return 3;
        int k = c.indexOf(':');
        if (k >= 0) c = c.substring(0, k);
        for (int i = 0; i < CONDIDS.length; i++) if (CONDIDS[i].equals(c)) return i + 1;
        return 0;
    }

    /** ONCONDCOND: the name of the condition of a CONDITION condition */
    public static String onCondCond() {
        RT.CondInfo ci = RT.currentInfo();
        if (ci == null || !ci.cond.startsWith("CONDITION:")) return "";
        return ci.cond.substring("CONDITION:".length());
    }

    /** ONGSOURCE: the source of CONVERSION (as GRAPHIC); the null string out of a CONVERSION ON-unit */
    public static String onGsource() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null || !ci.cond.equals("CONVERSION") ? "" : ci.onsource;
    }

    /** ONSUBCODE2: VSAM's return and reason codes of an I/O error; there are none here */
    public static long onSubcode2() { return 0; }

    public static String onArea() {
        RT.CondInfo ci = RT.currentInfo();
        return ci == null || !"AREA".equals(ci.cond) ? "" : ci.onarea;
    }

    /** the ASSERTION being handled (also in the ERROR or FINISH ON-unit it leads to), or null */
    private static RT.CondInfo assertion() {
        RT.CondInfo ci = RT.currentInfo();
        return ci != null && ci.cond.equals("ASSERTION") ? ci : null;
    }

    /** ONPACKAGE: the package (or outermost procedure) of the ASSERT that raised ASSERTION */
    public static String onPackage() { RT.CondInfo ci = assertion(); return ci == null ? "" : ci.onpackage; }

    /** ONTEXT: the TEXT of the failed ASSERT */
    public static String onText() { RT.CondInfo ci = assertion(); return ci == null ? "" : ci.ontext; }

    /** ONACTUAL and ONEXPECTED: the values of a failed ASSERT COMPARE, as CHARACTER */
    public static String onActual() { RT.CondInfo ci = assertion(); return ci == null ? "" : ci.onactual; }

    public static String onExpected() { RT.CondInfo ci = assertion(); return ci == null ? "" : ci.onexpected; }

    /** ONOPERATOR: the operator of a failed ASSERT COMPARE ('EQ' if it named none) */
    public static String onOperator() { RT.CondInfo ci = assertion(); return ci == null ? "" : ci.onoperator; }

    // ----------------------------------------------- SYSTEM

    /** SYSTEM(cmd): run the command (sh -c, or cmd /c on Windows); its exit code, or -1 if it cannot be run */
    public static long system(String cmd) {
        System.out.flush();
        System.err.flush();
        boolean win = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");
        try {
            ProcessBuilder pb = win ? new ProcessBuilder("cmd", "/c", cmd) : new ProcessBuilder("/bin/sh", "-c", cmd);
            pb.redirectErrorStream(false);
            pb.redirectOutput(ProcessBuilder.Redirect.PIPE);
            pb.redirectError(ProcessBuilder.Redirect.PIPE);
            pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
            Process pr = pb.start();
            // copied through System.out and System.err, so the output goes where the program's own goes
            Thread err = new Thread(() -> copy(pr.getErrorStream(), System.err));
            err.setDaemon(true);
            err.start();
            copy(pr.getInputStream(), System.out);
            int rc = pr.waitFor();
            err.join(2000);
            return rc;
        } catch (java.io.IOException | RuntimeException e) {
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private static void copy(java.io.InputStream in, java.io.PrintStream out) {
        byte[] buf = new byte[8192];
        try {
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (java.io.IOException e) {
            // the command ended
        }
    }

    // ----------------------------------------------- storage

    /** ALLOCSIZE(p): the bytes allocated at p (by ALLOCATE or NEW); 0 if p is not the start of an allocation */
    public static long allocSize(Object p) {
        if (!(p instanceof Rec)) return 0;
        Rec r = (Rec) p;
        if (r.view || r.freed) return 0;
        if (r.bytes > 0) return r.bytes;
        if (r.layout == null) return 0;
        try {
            return PFile.encode(r.m, r.layout).length;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** AVAILABLEAREA(a): the largest allocation that fits in the area */
    public static long availableArea(Object a) {
        Area x = (Area) a;
        if (x == null) return 0;
        synchronized (x) {
            return Math.max(0, x.size - x.used);
        }
    }

    /** storage of n bytes (blanks), which a BASED variable of any layout can overlay */
    private static Rec rawStorage(long n, String fn) {
        if (n < 0) throw RT.signal("ERROR", fn + ": the size is negative (" + n + ")");
        if (n > Integer.MAX_VALUE) throw RT.signal("STORAGE", fn + ": " + n + " bytes cannot be allocated");
        Rec r = new Rec(1, fn + " storage");
        r.m[0] = new String[] {" ".repeat((int) n)};
        r.layout = "C" + n;
        r.bytes = n;
        return r;
    }

    /** ALLOCATE(n [, a]): n bytes of storage (in the area a), as the ALLOCATE statement gets them */
    public static Object allocate(long n) { return rawStorage(n, "ALLOCATE"); }

    public static Object allocate(long n, Object area) {
        Rec r = rawStorage(n, "ALLOCATE");
        RT.areaAlloc(area, r, n, "");
        return r;
    }

    /** ALLOCNEXT(n, a): n bytes (a multiple of 8) in the area, or SYSNULL if there is no room (no condition) */
    public static Object allocNext(long n, Object area) {
        long bytes = (Math.max(n, 0) + 7) / 8 * 8;
        Area a = (Area) area;
        if (a == null) return null;
        synchronized (a) {
            if (a.used + bytes > a.size) return null;
            Rec r = rawStorage(bytes, "ALLOCNEXT");
            a.used += bytes;
            a.recs.add(r);
            r.area = a;
            return r;
        }
    }

    // ----------------------------------------------- numbers and pictures

    /** SCALE(x, n): x times RADIX(x)**n */
    public static double scale(double x, long n, boolean shortF) {
        int k = (int) Math.max(Integer.MIN_VALUE / 8, Math.min(Integer.MAX_VALUE / 8, n));
        double r = PFile.hexadec ? Math.scalb(x, 4 * k) : Math.scalb(x, k);
        if (shortF) r = (float) r;
        if (Double.isInfinite(r) && Double.isFinite(x)) throw RT.signal("OVERFLOW", "SCALE(" + x + ", " + n + ") is too large");
        return r;
    }

    private static Pic editPic(String pic) {
        try {
            return Pic.of(pic);
        } catch (RuntimeException e) {
            throw RT.signal("ERROR", "EDIT: '" + pic + "' is not a valid picture");
        }
    }

    /** EDIT(x, pic): x as a variable with that PICTURE would hold it */
    public static String editB(BigDecimal x, String pic) {
        Pic p = editPic(pic);
        if (!p.numeric()) return editS(x.toPlainString(), pic);
        if (p.kind == Pic.Kind.FLOAT) return p.edit(x.doubleValue());
        return p.edit(p.fit(x));
    }

    public static String editD(double x, String pic) {
        Pic p = editPic(pic);
        if (!p.numeric()) return editS(RT.fmtD(x, 16), pic);
        if (p.kind == Pic.Kind.FLOAT) return p.edit(x);
        return p.edit(p.fit(new BigDecimal(x)));
    }

    public static String editS(String x, String pic) {
        Pic p = editPic(pic);
        if (p.numeric()) {
            BigDecimal v = RT.strToDec(x, -1);
            return p.kind == Pic.Kind.FLOAT ? p.edit(v.doubleValue()) : p.edit(p.fit(v));
        }
        String s = x.length() >= p.len ? x.substring(0, p.len) : x + " ".repeat(p.len - x.length());
        return p.check(s);
    }

    /** MPSTR(x, r, n): x in n characters (truncated, or padded with blanks) */
    public static String mpstr(String x, long n) {
        if (n < 0) throw RT.signal("ERROR", "MPSTR: the length is negative (" + n + ")");
        return x.length() >= n ? x.substring(0, (int) n) : x + " ".repeat((int) n - x.length());
    }

    // ----------------------------------------------- entries

    /** the ENTRYADDR pseudovariable: the entry whose address p is (from ENTRYADDR) */
    public static Object entryOfAddr(Object p) {
        if (p == null || p instanceof Entry) return p;
        throw RT.signal("ERROR", "ENTRYADDR(e) = p: p is not the address of an entry (from ENTRYADDR)");
    }

    // ----------------------------------------------- QUICKSORTX, BINSEARCHX

    /** the array addr (ADDR(x)) refers to: its elements, by position */
    private static final class Elems {
        PArr arr;     // an array of scalars
        Rec rec;      // an array of structures: each member's array
        int count, lo, bytes;

        Elems(Object addr, long storage, String fn) {
            if (addr instanceof Ptr && ((Ptr) addr).base instanceof PArr) {
                arr = (PArr) ((Ptr) addr).base;
                count = arr.size;
                lo = arr.lo[0];
            } else if (addr instanceof Rec && ((Rec) addr).m.length > 0 && ((Rec) addr).m[0] instanceof PArr) {
                rec = (Rec) addr;
                PArr first = (PArr) rec.m[0];
                count = first.ext[0];
                lo = first.lo[0];
            } else {
                throw RT.signal("ERROR", fn + ": the array has no storage that can be pointed to here");
            }
            bytes = count == 0 ? 0 : (int) (storage / count);
        }

        /** a pointer to element i (0 is the first) */
        Object ptr(int i) {
            if (arr != null) return Ptrs.elem(arr, i, bytes);
            return Ptrs.structElem(rec, new long[] {lo + i}, bytes);
        }

        /** put the elements in the order: new element k is old element order[k] */
        void permute(int[] order) {
            if (arr != null) permute(arr, order);
            else for (Object o : rec.m) if (o instanceof PArr) permute((PArr) o, order);
        }

        private void permute(PArr a, int[] order) {
            int per = a.size / Math.max(1, a.ext[0]); // elements of each of the array's own elements
            Object data = a.l != null ? a.l : a.d != null ? a.d : a.s != null ? a.s : a.b != null ? a.b : a.o;
            Object copy = java.lang.reflect.Array.newInstance(data.getClass().getComponentType(), a.size);
            System.arraycopy(data, 0, copy, 0, a.size);
            for (int k = 0; k < order.length; k++) System.arraycopy(copy, order[k] * per, data, k * per, per);
        }
    }

    private static int compare(Object f, Object p, Object q, String fn) {
        Object r = RT.callEntry(f, new Object[] {cellFor(f, 0, p), cellFor(f, 1, q)}, "the compare function of " + fn);
        long v = r instanceof Number ? ((Number) r).longValue() : 0;
        return Long.signum(v);
    }

    /** an argument for parameter i of entry f: the pointer, or a cell holding it (a parameter passed by reference) */
    private static Object cellFor(Object f, int i, Object p) {
        Class<?> c = ((Entry) f).method().getParameterTypes()[i];
        return c.isArray() && !c.isInstance(p) ? new Object[] {p} : p;
    }

    /** QUICKSORTX(x, f): sort x in place, comparing elements with f(ADDR(x(i)), ADDR(x(j))) */
    public static void quickSortX(Object addr, long storage, Object f) {
        if (f == null) throw RT.signal("ERROR", "QUICKSORTX: the compare function has no value");
        Elems e = new Elems(addr, storage, "QUICKSORTX");
        Integer[] idx = new Integer[e.count];
        Object[] ptrs = new Object[e.count];
        for (int i = 0; i < e.count; i++) {
            idx[i] = i;
            ptrs[i] = e.ptr(i);
        }
        java.util.Arrays.sort(idx, (x, y) -> x.equals(y) ? 0 : compare(f, ptrs[x], ptrs[y], "QUICKSORTX"));
        int[] order = new int[e.count];
        for (int k = 0; k < order.length; k++) order[k] = idx[k];
        e.permute(order);
    }

    /** BINSEARCHX(x, p, f [, n [, m]]): where the key at p is in the sorted x, with f(ADDR(x(i)), p); 0 if not */
    public static long binSearchX(Object addr, long storage, Object f, Object key, long n, long m) {
        if (f == null) throw RT.signal("ERROR", "BINSEARCHX: the compare function has no value");
        Elems e = new Elems(addr, storage, "BINSEARCHX");
        if (n == Long.MIN_VALUE) n = e.lo;
        if (m < 0) m = e.lo + e.count - n;
        if (n < e.lo || m < 0 || n - e.lo + m > e.count)
            throw RT.signal("SUBSCRIPTRANGE", "BINSEARCHX: elements " + n + " to " + (n + m - 1) + " are outside the array ("
                    + e.lo + ":" + (e.lo + e.count - 1) + ")");
        int lo = (int) (n - e.lo), hi = (int) (n - e.lo + m) - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int c = compare(f, e.ptr(mid), key, "BINSEARCHX");
            if (c == 0) return mid + 1;
            if (c < 0) lo = mid + 1;
            else hi = mid - 1;
        }
        return 0;
    }

    // ============================================================ IBM built-ins, batch 4

    // ----------------------------------------------- LIST parameters: VARGLIST

    private static final ThreadLocal<Rec> VARGS = new ThreadLocal<>();

    /** a call of a procedure with a LIST parameter: the arguments after it, each padded to a multiple of 4 bytes */
    public static void setVargs(Object[] cells, String layout) { setVargs(cells, layout, 0); }

    /** byAddr 1: each cell holds a pointer to an argument (BYADDR), which takes the size of a pointer, unpadded */
    public static void setVargs(Object[] cells, String layout, int byAddr) {
        String[] items = layout.isEmpty() ? new String[0] : layout.split(",");
        java.util.List<Object> parts = new java.util.ArrayList<>();
        StringBuilder lay = new StringBuilder();
        long bytes = 0;
        for (int i = 0; i < items.length; i++) {
            int n = PFile.size(items[i]);
            parts.add(cells[i]);
            if (lay.length() > 0) lay.append(',');
            lay.append(items[i]);
            int pad = byAddr != 0 ? 0 : (4 - n % 4) % 4;
            if (pad > 0) {
                parts.add(new String[] {" ".repeat(pad)});
                lay.append(",C").append(pad);
            }
            bytes += n + pad;
        }
        Rec r = new Rec(parts.size(), "VARGLIST");
        for (int i = 0; i < parts.size(); i++) r.m[i] = parts.get(i);
        r.layout = lay.toString();
        r.bytes = bytes;
        VARGS.set(r);
    }

    /** on entry to a procedure with a LIST parameter: what the call passed after it (VARGLIST points to it) */
    public static Object takeVargs() {
        Rec r = VARGS.get();
        VARGS.remove();
        if (r != null) return r;
        Rec e = new Rec(0, "VARGLIST");
        e.layout = "";
        return e;
    }

    /** VARGSIZE: STORAGE(x) rounded up to a multiple of 4 */
    public static long vargSize(long n) { return (n + 3) / 4 * 4; }

    // ----------------------------------------------- CS, CDS, CHECKSTG, THREADID

    private static final Object CS_LOCK = new Object();

    private static int compareSwap(Object p, Object q, long x, int n, String fn) {
        synchronized (CS_LOCK) {
            byte[] old = Views.read(p, n, fn), cur = Views.read(q, n, fn);
            if (java.util.Arrays.equals(old, cur)) {
                byte[] b = new byte[n];
                for (int i = 0; i < n; i++) b[i] = (byte) (x >>> (8 * (n - 1 - i)));
                Views.write(q, b, fn);
                return 0;
            }
            Views.write(p, cur, fn);
            return 1;
        }
    }

    /** CS(p, q, x): if the FIXED BIN(31) at q equals the one at p, x replaces it (0); otherwise it is copied to p (1) */
    public static long cs(Object p, Object q, long x) { return compareSwap(p, q, x, 4, "CS"); }

    /** CDS: as CS, for FIXED BIN(63) values */
    public static long cds(Object p, Object q, long x) { return compareSwap(p, q, x, 8, "CDS"); }

    /** CHECKSTG: storage here cannot be overwritten past its end, so it is never corrupted */
    public static String checkStg() { return "1"; }

    public static String checkStg(Object p) { return "1"; }

    /** THREADID(t): the address of the thread identifier (a FIXED BIN(63)) of the task t */
    public static Object threadId(Object task) {
        Task t = (Task) task;
        Thread th = t == null ? null : t.thread;
        if (th == null) throw RT.signal("ERROR", "THREADID: the task has not been attached");
        Rec r = new Rec(1, "THREADID");
        r.m[0] = new long[] {th.getId()};
        r.layout = "B8";
        r.bytes = 8;
        return r;
    }

    // ----------------------------------------------- FOLDEDFULLMATCH, FOLDEDSIMPLEMATCH

    /** CHARACTER text as Unicode: UTF-8 if it is valid UTF-8, otherwise its own characters */
    private static String asUnicode(String s, boolean wide) {
        if (wide) return s;
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) {
            char c = s.charAt(i);
            if (c > 0xFF) return s;
            b[i] = (byte) c;
        }
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(b)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return s;
        }
    }

    /** 0 if x and y are the same when case-folded (full folding: SS matches ß), 1 if not */
    public static long foldedMatch(String x, boolean xw, String y, boolean yw, boolean full) {
        String a = asUnicode(x, xw), b = asUnicode(y, yw);
        if (full) {
            java.util.Locale r = java.util.Locale.ROOT;
            return a.toUpperCase(r).toLowerCase(r).equals(b.toUpperCase(r).toLowerCase(r)) ? 0 : 1;
        }
        int[] p = a.codePoints().toArray(), q = b.codePoints().toArray();
        if (p.length != q.length) return 1;
        for (int i = 0; i < p.length; i++)
            if (Character.toLowerCase(Character.toUpperCase(p[i])) != Character.toLowerCase(Character.toUpperCase(q[i]))) return 1;
        return 0;
    }

    // ----------------------------------------------- REGEX

    private static final java.util.Map<String, java.util.regex.Pattern> PATTERNS =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, java.util.regex.Pattern> e) { return size() > 64; }
            });

    /** a POSIX extended regular expression as a Java one: [:alpha:] and the other classes inside brackets */
    static java.util.regex.Pattern ere(String p) {
        java.util.regex.Pattern c = PATTERNS.get(p);
        if (c != null) return c;
        String j = p;
        String[][] classes = {{"alpha", "Alpha"}, {"digit", "Digit"}, {"alnum", "Alnum"}, {"upper", "Upper"}, {"lower", "Lower"},
            {"space", "Space"}, {"blank", "Blank"}, {"punct", "Punct"}, {"print", "Print"}, {"graph", "Graph"},
            {"cntrl", "Cntrl"}, {"xdigit", "XDigit"}};
        for (String[] k : classes) j = j.replace("[:" + k[0] + ":]", "\\p{" + k[1] + "}");
        try {
            c = java.util.regex.Pattern.compile(j);
        } catch (java.util.regex.PatternSyntaxException e) {
            throw RT.signal("ERROR", "REGEX: '" + p + "' is not a valid regular expression (" + e.getDescription() + ")");
        }
        PATTERNS.put(p, c);
        return c;
    }

    /** REGEX: the first match of p in x from position n, the longest there (as POSIX): index * 2**32 + length; -1 if none */
    public static long regex(String p, String x, long n) {
        if (n < 1 || n > x.length() + 1) {
            if (!Conds.disabled("STRINGRANGE"))
                throw RT.signal("STRINGRANGE", "REGEX: the start " + n + " is outside the string (length " + x.length() + ")");
            return -1;
        }
        java.util.regex.Matcher m = ere(p).matcher(x);
        if (!m.find((int) n - 1)) return -1;
        int s = m.start(), e = m.end();
        for (int k = x.length(); k > e; k--) {
            m.region(s, k);
            if (m.matches()) {
                e = k;
                break;
            }
        }
        return ((long) (s + 1) << 32) | (e - s);
    }

    public static long regexIndex(long m) { return m < 0 ? 0 : m >>> 32; }

    public static long regexLength(long m) { return m < 0 ? 0 : m & 0xFFFFFFFFL; }

    public static long regexResult(long m) { return m < 0 ? 1 : 0; }

    // ============================================================ IBM built-ins, batch 5: workstation files

    private static PFile openFile(Object f, String fn) {
        PFile p = RT.file(f);
        if (!p.open) {
            RT.pendingInfo.set(new RT.CondInfo("ERROR", 1010));
            throw RT.signal("ERROR", fn + ": file " + p.name + " is not open");
        }
        return p;
    }

    private static RuntimeException badAttr(PFile p, String fn, String c) {
        RT.pendingInfo.set(new RT.CondInfo("ERROR", 1010));
        return RT.signal("ERROR", fn + ": '" + c + "' is not an attribute that can be asked of file " + p.name);
    }

    /** FILEOPEN(f): '1'B if the file is open */
    public static String fileOpen(Object f) { return RT.file(f).open ? "1" : "0"; }

    /** FILEREAD(f, p, n): up to n bytes from the TYPE(U) file to p; the bytes read */
    public static long fileRead(Object f, Object p, long n) {
        byte[] b = openFile(f, "FILEREAD").fileRead(n);
        if (b.length > 0) Views.write(p, b, "FILEREAD");
        return b.length;
    }

    /** FILEWRITE(f, p, n): the n bytes at p to the TYPE(U) file; the bytes written */
    public static long fileWrite(Object f, Object p, long n) {
        PFile x = openFile(f, "FILEWRITE");
        return x.fileWrite(n <= 0 ? new byte[0] : Views.read(p, n, "FILEWRITE"));
    }

    public static long fileSeek(Object f, long n, long origin) { return openFile(f, "FILESEEK").fileSeek(n, origin); }

    public static long fileTell(Object f) { return openFile(f, "FILETELL").fileTell(); }

    /** FILEID(f): a number for the open file (its PL/I file's number here: there is no DCB) */
    public static long fileId(Object f) { return openFile(f, "FILEID").id; }

    /** FILENEW([f]): a new file, with the attributes and ENVIRONMENT of f (if given) */
    public static Object fileNew() { return RT.newFile(null); }

    public static Object fileNew(Object f) { return RT.newFile(RT.file(f)); }

    /** FILEDDINT(f, c): BLKSIZE, BUFSIZE, DELAY, FILESIZE, KEYLEN, KEYLOC, RECSIZE, RETRY */
    public static long fileDdInt(Object f, String c) {
        PFile p = openFile(f, "FILEDDINT");
        switch (c.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "BLKSIZE": case "BUFSIZE": case "DELAY": case "RETRY": case "KEYLOC": return 0;
            case "KEYLEN": return 0;
            case "RECSIZE": return p.is(PFile.STREAM) ? p.linesize : Math.max(p.recsize, 0);
            case "FILESIZE":
                try {
                    if (p.raf != null) return p.raf.length();
                    return p.path != null && java.nio.file.Files.exists(p.path) ? java.nio.file.Files.size(p.path) : 0;
                } catch (java.io.IOException e) {
                    return 0;
                }
            default: throw badAttr(p, "FILEDDINT", c);
        }
    }

    /** FILEDDTEST(f, c): 1 if the attribute applies to the file */
    public static long fileDdTest(Object f, String c) {
        PFile p = openFile(f, "FILEDDTEST");
        String env = (p.env + " " + p.titleEnv).toUpperCase(java.util.Locale.ROOT);
        switch (c.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "APPEND": return p.append ? 1 : 0;
            case "PRINT": return p.is(PFile.PRINT) ? 1 : 0;
            case "CTLASA": return env.contains("CTLASA") ? 1 : 0;
            case "GRAPHIC": return env.contains("GRAPHIC") ? 1 : 0;
            case "BKWD": case "DELIMIT": case "DESCENDKEY": case "GENKEY": case "LRMSKIP": case "PROMPT":
            case "SCALARVARYING": case "SKIP0":
                return env.contains(c.trim().toUpperCase(java.util.Locale.ROOT)) ? 1 : 0;
            default: throw badAttr(p, "FILEDDTEST", c);
        }
    }

    /** FILEDDWORD(f, c): ACCESS, ACTION, AMTHD, CHARSET, DSORG, FILENAME, ORGANIZATION, PUTPAGE, RECFM, SHARE, TYPE, TYPEF */
    public static String fileDdWord(Object f, String c) {
        PFile p = openFile(f, "FILEDDWORD");
        switch (c.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "ACCESS": return p.is(PFile.DIRECT) ? "DIRECT" : "SEQUENTIAL";
            case "ACTION": return p.is(PFile.UPDATE) ? "UPDATE" : p.is(PFile.OUTPUT) ? "OUTPUT" : "INPUT";
            case "AMTHD": return p.org == PFile.INDEXED ? "ISAM" : "FILESYS";
            case "CHARSET": return "EBCDIC".equals(p.charset) || p.charset == null && !CharMap.rep.ascii() ? "EBCDIC" : "ASCII";
            case "DSORG": return p.term ? "" : "zFS";
            case "FILENAME":
                return p.term ? "" : p.path != null ? p.path.toAbsolutePath().toString() : p.title != null ? p.title : "";
            case "ORGANIZATION":
                return p.org == PFile.INDEXED ? "INDEXED" : p.org == PFile.REGIONAL ? "REGIONAL(1)" : "CONSECUTIVE";
            case "PUTPAGE": return p.is(PFile.PRINT) ? "YES" : "NO";
            case "RECFM": return p.typeU ? "U" : p.fixed ? "F" : "V";
            case "SHARE": return "NONE";
            case "TYPE": return p.is(PFile.RECORD) ? "RECORD" : "STREAM";
            case "TYPEF": return p.typeU ? "U" : p.prefix != 0 ? "VARIABLE" : p.fixed ? "FIXED" : "TEXT";
            default: throw badAttr(p, "FILEDDWORD", c);
        }
    }

    // ------------------------------------------------- batch 6: UCHAR, UTF-8/16/32 buffers

    /** a UCHAR string as Java text: its length counts code points; nonvarying, it is padded with blanks */
    public static String fitU(String s, int n, boolean varying) {
        int c = s.codePointCount(0, s.length());
        if (c > n) return s.substring(0, s.offsetByCodePoints(0, n));
        return varying || c == n ? s : s + " ".repeat(n - c);
    }

    /** SUBSTR of a UCHAR string (positions count code points); n is Long.MIN_VALUE if omitted */
    public static String substrU(String s, long i, long n) {
        int c = s.codePointCount(0, s.length());
        if (n == Long.MIN_VALUE) n = c - i + 1;
        if (i < 1 || n < 0 || i - 1 + n > c) {
            RT.strRangeGoOn("SUBSTR(UCHAR string of length " + c + ", " + i + ", " + n + ")");
            long a = Math.max(i, 1), e = Math.min(i - 1 + Math.max(n, 0), c);
            if (a > e) return "";
            i = a;
            n = e - a + 1;
        }
        int from = s.offsetByCodePoints(0, (int) i - 1);
        return s.substring(from, s.offsetByCodePoints(from, (int) n));
    }

    private static int cpIndex(String s, long start) {
        int c = s.codePointCount(0, s.length());
        return start < 1 || start > c + 1 ? -1 : s.offsetByCodePoints(0, (int) start - 1);
    }

    /** INDEX of a UCHAR string: positions count code points */
    public static long indexU(String s, String t, long start) {
        int at = cpIndex(s, start);
        if (at < 0 || t.isEmpty()) return 0;
        int r = s.indexOf(t, at);
        return r < 0 ? 0 : s.codePointCount(0, r) + 1;
    }

    public static long verifyU(String s, String t, long start) {
        int at = cpIndex(s, start);
        if (at < 0) return 0;
        long pos = start;
        for (int i = at; i < s.length(); i += Character.charCount(s.codePointAt(i)), pos++)
            if (t.indexOf(s.codePointAt(i)) < 0) return pos;
        return 0;
    }

    /** UNSPEC of a UCHAR value: its UTF-8 bytes; prefix 1: after a 2-byte count of characters (VARYING), 2: then a null byte (VARYINGZ) */
    public static String unspecU(String s, int prefix) {
        StringBuilder sb = new StringBuilder();
        if (prefix == 1) sb.append(bits(s.codePointCount(0, s.length()), 16));
        for (byte x : s.getBytes(java.nio.charset.StandardCharsets.UTF_8)) sb.append(bits(x & 0xFF, 8));
        if (prefix == 2) sb.append(bits(0, 8));
        return sb.toString();
    }

    /** UNSPEC of a UCHAR value; with prefix 0 (nonvarying) and n >= 0, the 4n bytes of a UCHAR(n) (see PFile.ucharBytes) */
    public static String unspecU(String s, int prefix, int n) {
        if (prefix != 0 || n < 0) return unspecU(s, prefix);
        StringBuilder sb = new StringBuilder();
        for (byte x : PFile.ucharBytes(s, 'R', n)) sb.append(bits(x & 0xFF, 8));
        return sb.toString();
    }

    /** the UCHAR value of n characters at most whose bytes are bits (prefix as for unspecU) */
    public static String bitsToUchar(String b, int prefix, int n) {
        if (prefix == 0) b = RT.fitBit(b, 32 * n);
        byte[] r = new byte[b.length() / 8];
        for (int i = 0; i < r.length; i++) r[i] = (byte) longOf(b.substring(8 * i, 8 * i + 8));
        return PFile.ucharString(r, 0, prefix == 2 ? 'N' : prefix == 1 ? 'D' : 'R', n);
    }

    /** BYTELENGTH(x): the bytes x takes as UTF-8 */
    public static long bytelength(String x) {
        return x.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    private static String rep(String c, long n, String fn) {
        if (n < 0) throw RT.signal("ERROR", fn + "(" + n + "): the length is negative");
        return c.repeat((int) n);
    }

    public static String uhigh(long n) { return rep(new String(Character.toChars(0x10FFFF)), n, "UHIGH"); }

    public static String ulow(long n) { return rep("\0", n, "ULOW"); }

    public static String whigh(long n) { return rep("￿", n, "WHIGH"); }

    public static String wlow(long n) { return rep("\0", n, "WLOW"); }

    /** CHARGRAPHIC(x, y): GRAPHIC text as CHARACTER, y long (plic has no shift codes, so no mixed string) */
    public static String chargraphic(String x, long y) {
        if (y < 0) throw RT.signal("ERROR", "CHARGRAPHIC: the length is negative (" + y + ")");
        return RT.fitChar(x, (int) y);
    }

    /** HEX8, HEXIMAGE8: the digits as UTF-8 (ASCII) bytes, whatever the program's code page */
    public static String utf8Text(String ascii) {
        byte[] b = ascii.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return CharMap.rep.chars(b, 0, b.length);
    }

    private static String ascii(byte[] b) { return new String(b, java.nio.charset.StandardCharsets.ISO_8859_1); }

    private static final java.nio.charset.Charset U16 = java.nio.charset.StandardCharsets.UTF_16BE,
            U32 = java.nio.charset.Charset.forName("UTF-32BE");

    /** strict decoding: null if b is not valid in charset cs */
    private static String decode(byte[] b, java.nio.charset.Charset cs) {
        try {
            return cs.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(b)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
    }

    private static byte[] encode(String s, java.nio.charset.Charset cs) {
        try {
            java.nio.ByteBuffer bb = cs.newEncoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(s));
            byte[] out = new byte[bb.remaining()];
            bb.get(out);
            return out;
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
    }

    /** UTF-16 text in a buffer (big-endian, as WIDECHAR is held); null if it is not valid */
    private static String utf16(byte[] b) {
        if (b.length % 2 != 0) return null;
        String s = units16(b);
        return uvalidW0(s) != 0 ? null : s;
    }

    /** the UTF-16 code units in b (big-endian), as they are: no check, no replacement */
    private static String units16(byte[] b) {
        char[] c = new char[b.length / 2];
        for (int i = 0; i < c.length; i++) c[i] = (char) ((b[2 * i] & 0xFF) << 8 | b[2 * i + 1] & 0xFF);
        return new String(c);
    }

    private static String utf16Source(Object q, long n, String fn) {
        String s = utf16(source(q, n, fn));
        if (s == null) throw RT.signal("ERROR", fn + ": the source is not valid UTF-16");
        return s;
    }

    public static long hexDecode8(Object p, long m, Object q, long n) {
        return target(p, m, hexDigits(ascii(source(q, n, "HEXDECODE8")), "HEXDECODE8"), "HEXDECODE8");
    }

    private static byte[] hexDigits(String h, String fn) {
        if (h.length() % 2 != 0) throw RT.signal("CONVERSION", fn + ": the source has an odd number of hexadecimal digits");
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(h.charAt(2 * i), 16), lo = Character.digit(h.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) throw RT.signal("CONVERSION", fn + ": the source contains a character that is not a hexadecimal digit");
            out[i] = (byte) (hi * 16 + lo);
        }
        return out;
    }

    public static long base64Encode8(Object p, long m, Object q, long n) {
        byte[] src = source(q, n, "BASE64ENCODE8");
        return target(p, m, java.util.Base64.getEncoder().encode(src), "BASE64ENCODE8");
    }

    public static long base64Encode16(Object p, long m, Object q, long n) {
        byte[] src = source(q, n, "BASE64ENCODE16");
        return target(p, m, java.util.Base64.getEncoder().encodeToString(src).getBytes(U16), "BASE64ENCODE16");
    }

    private static byte[] unbase64(String text, String fn) {
        try {
            return java.util.Base64.getMimeDecoder().decode(text.trim());
        } catch (IllegalArgumentException e) {
            throw RT.signal("CONVERSION", fn + ": the source is not base 64 text (" + e.getMessage() + ")");
        }
    }

    public static long base64Decode8(Object p, long m, Object q, long n) {
        return target(p, m, unbase64(ascii(source(q, n, "BASE64DECODE8")), "BASE64DECODE8"), "BASE64DECODE8");
    }

    public static long base64Decode16(Object p, long m, Object q, long n) {
        return target(p, m, unbase64(utf16Source(q, n, "BASE64DECODE16"), "BASE64DECODE16"), "BASE64DECODE16");
    }

    /** WSCOLLAPSE: \t \f \v \n \r become blanks; leading and trailing blanks go; interior runs become one */
    private static String wsCollapse(String s) {
        StringBuilder sb = new StringBuilder();
        boolean blank = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\f' || c == 0x0B || c == '\n' || c == '\r') {
                blank = sb.length() > 0;
            } else {
                if (blank) sb.append(' ');
                blank = false;
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** WSREPLACE: \t \f \v \n become blanks */
    private static String wsReplace(String s) {
        StringBuilder sb = new StringBuilder(s);
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == '\t' || c == '\f' || c == 0x0B || c == '\n') sb.setCharAt(i, ' ');
        }
        return sb.toString();
    }

    private static String chars(Object q, long n, String fn) {
        byte[] b = source(q, n, fn);
        return CharMap.rep.chars(b, 0, b.length);
    }

    public static long wsCollapse(Object p, long m, Object q, long n) {
        return target(p, m, CharMap.rep.bytes(wsCollapse(chars(q, n, "WSCOLLAPSE"))), "WSCOLLAPSE");
    }

    public static long wsCollapse16(Object p, long m, Object q, long n) {
        return target(p, m, wsCollapse(utf16Source(q, n, "WSCOLLAPSE16")).getBytes(U16), "WSCOLLAPSE16");
    }

    public static long wsReplace(Object p, long m, Object q, long n) {
        return target(p, m, CharMap.rep.bytes(wsReplace(chars(q, n, "WSREPLACE"))), "WSREPLACE");
    }

    public static long wsReplace16(Object p, long m, Object q, long n) {
        return target(p, m, wsReplace(utf16Source(q, n, "WSREPLACE16")).getBytes(U16), "WSREPLACE16");
    }

    /** XMLSCRUB16: as XMLSCRUB, on UTF-16 text; a code that is not valid UTF-16 becomes a blank */
    public static long xmlScrub16(Object p, long m, Object q, long n) {
        byte[] b = source(q, n, "XMLSCRUB16");
        if (b.length % 2 != 0) throw RT.signal("ERROR", "XMLSCRUB16: the source length (" + n + ") is odd, so it is not UTF-16");
        String s = units16(b);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                sb.append(c).append(s.charAt(++i));
            } else if (Character.isSurrogate(c)) {
                sb.append(' ');
            } else {
                Xml.scrubChar(sb, c);
            }
        }
        return target(p, m, sb.toString().getBytes(U16), "XMLSCRUB16");
    }

    /** MEMCUxy: from UTF-x to UTF-y (1 = 8, 2 = 16, 4 = 32; big-endian); -1 if the source is not valid or p is too small */
    private static long memcu(Object p, long m, Object q, long n, int from, int to, String fn) {
        if (m < 0 || n < 0) throw RT.signal("ERROR", fn + ": a buffer length is negative");
        if (m == 0 || n == 0) return 0;
        byte[] b = Views.read(q, n, fn);
        String s = from == 1 ? decode(b, java.nio.charset.StandardCharsets.UTF_8) : from == 2 ? utf16(b) : decode(b, U32);
        if (s == null) return -1;
        byte[] out = to == 1 ? s.getBytes(java.nio.charset.StandardCharsets.UTF_8) : s.getBytes(to == 2 ? U16 : U32);
        return target(p, m, out, fn);
    }

    public static long memcu12(Object p, long m, Object q, long n) { return memcu(p, m, q, n, 1, 2, "MEMCU12"); }
    public static long memcu14(Object p, long m, Object q, long n) { return memcu(p, m, q, n, 1, 4, "MEMCU14"); }
    public static long memcu21(Object p, long m, Object q, long n) { return memcu(p, m, q, n, 2, 1, "MEMCU21"); }
    public static long memcu24(Object p, long m, Object q, long n) { return memcu(p, m, q, n, 2, 4, "MEMCU24"); }
    public static long memcu41(Object p, long m, Object q, long n) { return memcu(p, m, q, n, 4, 1, "MEMCU41"); }
    public static long memcu42(Object p, long m, Object q, long n) { return memcu(p, m, q, n, 4, 2, "MEMCU42"); }

    /** the Java character set of an IBM code page (CCSID) */
    static java.nio.charset.Charset codePage(long cp) {
        switch ((int) cp) {
            case 367: return java.nio.charset.StandardCharsets.US_ASCII;
            case 819: return java.nio.charset.StandardCharsets.ISO_8859_1;
            case 1208: return java.nio.charset.StandardCharsets.UTF_8;
            case 1200: case 13488: case 17584: return U16;
            case 1202: return java.nio.charset.StandardCharsets.UTF_16LE;
            case 1232: case 1236: return U32;
            case 1234: return java.nio.charset.Charset.forName("UTF-32LE");
            default:
        }
        for (String name : new String[] {"IBM" + String.format("%03d", cp), "IBM0" + cp, "x-IBM" + cp, "Cp" + cp, "windows-" + cp}) {
            try {
                if (java.nio.charset.Charset.isSupported(name)) return java.nio.charset.Charset.forName(name);
            } catch (java.nio.charset.IllegalCharsetNameException e) {
                // try the next spelling
            }
        }
        throw RT.signal("ERROR", "MEMCONVERT: code page " + cp + " is not supported");
    }

    /** MEMCONVERT(p, n, c, q, m, d [, t]): the m bytes at q in code page d, written to the n bytes at p in code page c */
    public static long memconvert(Object p, long n, long c, Object q, long m, long d) {
        java.nio.charset.Charset to = codePage(c), from = codePage(d);
        if (n < 0 || m < 0) throw RT.signal("ERROR", "MEMCONVERT: a buffer length is negative");
        if (n == 0 || m == 0) return 0;
        String s = decode(Views.read(q, m, "MEMCONVERT"), from);
        byte[] out = s == null ? null : encode(s, to);
        if (out == null) return -1;
        return target(p, n, out, "MEMCONVERT");
    }

    /** the technique t is accepted and ignored (Java's converters have one technique) */
    public static long memconvert(Object p, long n, long c, Object q, long m, long d, String t) {
        if (t.length() > 8) throw RT.signal("ERROR", "MEMCONVERT: the technique '" + t + "' is longer than 8 characters");
        return memconvert(p, n, c, q, m, d);
    }
}
