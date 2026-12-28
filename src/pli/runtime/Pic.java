package pli.runtime;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PICTURE specifications: analysis, editing (number to characters), de-editing (characters to
 * number) and validation of character pictures.
 *
 * Numeric picture characters: 9 Z * Y (digit positions), V (assumed decimal point), insertion
 * characters , . / B, the signs S + - and the currency symbol $ (static when written once,
 * drifting when repeated), CR and DB at the end, and E or K followed by the exponent of a
 * floating-point picture. Character pictures use X (any character), A (letter or blank)
 * and 9 (digit or blank). A repetition factor (n) repeats the following character.
 */
public final class Pic {
    public enum Kind { FIXED, FLOAT, CHARACTER }

    /** OVERPUNCH: T, I or R, a digit that carries the sign (zoned decimal, as z/OS records have it) */
    private enum Tk { DIGIT, DRIFT_FIRST, DRIFT_DIGIT, SIGN, INSERT, POINT, CRDB, OVERPUNCH }

    private static final class El {
        final Tk tk;
        final char c;      // the picture character (for CRDB: 'C' or 'D')
        El(Tk tk, char c) { this.tk = tk; this.c = c; }
    }

    /** one fixed-point part: the whole picture, or the mantissa or exponent of a float picture */
    private static final class Part {
        final List<El> els = new ArrayList<>();
        int p, q, len;
        boolean signed, hasNine, star;
    }

    public final String text;
    public final Kind kind;
    /** digit positions and the number of them after V (mantissa for a float picture) */
    public final int p, q;
    /** characters of the edited value */
    public final int len;
    private final Part mant, exp;
    private final char expChar;

    private static final ConcurrentHashMap<String, Pic> CACHE = new ConcurrentHashMap<>();

    public static Pic of(String text) {
        Pic p = CACHE.get(text);
        if (p == null) {
            p = new Pic(normalize(text));
            CACHE.put(text, p);
        }
        return p;
    }

    /** upper case, repetition factors expanded; IllegalArgumentException for a malformed one */
    public static String normalize(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toUpperCase(s.charAt(i));
            if (c == '(') {
                int j = s.indexOf(')', i);
                if (j < 0 || j == i + 1 || j + 1 >= s.length())
                    throw new IllegalArgumentException("a repetition factor (n) must be followed by a picture character");
                int n;
                try {
                    n = Integer.parseInt(s.substring(i + 1, j).trim());
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("bad repetition factor (" + s.substring(i + 1, j) + ")");
                }
                if (n < 0 || n > 32767) throw new IllegalArgumentException("bad repetition factor (" + n + ")");
                char r = Character.toUpperCase(s.charAt(j + 1));
                for (int k = 0; k < n; k++) b.append(r);
                i = j + 1;
            } else if (c != ' ') {
                b.append(c);
            } else {
                throw new IllegalArgumentException("a picture cannot contain blanks (use B)");
            }
        }
        if (b.length() == 0) throw new IllegalArgumentException("the picture is empty");
        return b.toString();
    }

    private Pic(String s) {
        text = s;
        if (s.matches("[X9A]+") && s.matches(".*[XA].*")) {
            kind = Kind.CHARACTER;
            p = q = 0;
            len = s.length();
            mant = exp = null;
            expChar = 0;
            return;
        }
        int e = -1;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == 'E' || s.charAt(i) == 'K') { e = i; break; }
        if (e >= 0) {
            kind = Kind.FLOAT;
            expChar = s.charAt(e);
            mant = part(s.substring(0, e), true);
            exp = part(s.substring(e + 1), false);
            if (exp.q > 0) throw new IllegalArgumentException("the exponent of a float picture cannot contain V");
            if (exp.p == 0) throw new IllegalArgumentException("the exponent of a float picture needs digit positions");
            len = mant.len + (expChar == 'E' ? 1 : 0) + exp.len;
        } else {
            kind = Kind.FIXED;
            expChar = 0;
            mant = part(s, true);
            exp = null;
            len = mant.len;
        }
        if (mant.p == 0) throw new IllegalArgumentException("a numeric picture needs digit positions (9, Z, * ...)");
        p = mant.p;
        q = mant.q;
        if (kind == Kind.FIXED && p > 31) throw new IllegalArgumentException("a FIXED picture can have at most 31 digits");
    }

    private static boolean signChar(char c) { return c == '$' || c == '+' || c == '-' || c == 'S'; }

    private static Part part(String s, boolean allowV) {
        Part pt = new Part();
        int n = s.length();
        int end = n;
        if (s.endsWith("CR") || s.endsWith("DB")) end = n - 2;
        // which sign character drifts: one that occurs more than once
        char drift = 0;
        for (char c : new char[] {'$', '+', '-', 'S'}) {
            int k = 0;
            for (int i = 0; i < end; i++) if (s.charAt(i) == c) k++;
            if (k > 1) {
                if (drift != 0) throw new IllegalArgumentException("only one character can drift in a picture");
                drift = c;
            }
        }
        boolean firstDrift = true, point = false;
        int signs = 0;
        for (int i = 0; i < end; i++) {
            char c = s.charAt(i);
            El el;
            switch (c) {
                case '9':
                    pt.hasNine = true;
                    el = new El(Tk.DIGIT, c);
                    break;
                case 'Z': case 'Y':
                    el = new El(Tk.DIGIT, c);
                    break;
                case '*':
                    pt.star = true;
                    el = new El(Tk.DIGIT, c);
                    break;
                case 'V':
                    if (!allowV || point) throw new IllegalArgumentException("V can appear only once, in the mantissa");
                    point = true;
                    el = new El(Tk.POINT, c);
                    break;
                case ',': case '.': case '/': case 'B':
                    el = new El(Tk.INSERT, c);
                    break;
                case 'T': case 'I': case 'R':
                    // T: the sign is overpunched on the digit; I: only if positive; R: only if negative
                    if (++signs > 1 || pt.signed) throw new IllegalArgumentException("a picture can have only one sign (T, I and R are one)");
                    pt.signed = true;
                    pt.hasNine = true;
                    el = new El(Tk.OVERPUNCH, c);
                    break;
                default:
                    if (!signChar(c)) throw new IllegalArgumentException("'" + c + "' is not a picture character");
                    if (c != '$') pt.signed = true;
                    if (c == drift) {
                        el = new El(firstDrift ? Tk.DRIFT_FIRST : Tk.DRIFT_DIGIT, c);
                        firstDrift = false;
                    } else {
                        if (c != '$' && (++signs > 1 || hasOverpunch(pt))) throw new IllegalArgumentException("a picture can have only one sign");
                        el = new El(Tk.SIGN, c);
                    }
            }
            if (el.tk == Tk.DIGIT || el.tk == Tk.DRIFT_DIGIT || el.tk == Tk.OVERPUNCH) {
                pt.p++;
                if (point) pt.q++;
            }
            pt.els.add(el);
            if (el.tk != Tk.POINT) pt.len++;
        }
        if (end < n) {
            if (pt.signed) throw new IllegalArgumentException("a picture can have only one sign (CR/DB is one)");
            pt.signed = true;
            pt.els.add(new El(Tk.CRDB, s.charAt(end)));
            pt.len += 2;
        }
        return pt;
    }

    private static boolean hasOverpunch(Part pt) {
        for (El el : pt.els) if (el.tk == Tk.OVERPUNCH) return true;
        return false;
    }

    /** digit d with the sign overpunched: '{', 'A'..'I' positive; '}', 'J'..'R' negative */
    private static char overpunch(char d, boolean neg) {
        if (d == '0') return neg ? '}' : '{';
        return (char) ((neg ? 'J' : 'A') + d - '1');
    }

    public boolean numeric() { return kind != Kind.CHARACTER; }

    // ------------------------------------------------------------------ editing

    /** the edited form of v (a FIXED picture) */
    public String edit(BigDecimal v) {
        if (kind == Kind.FLOAT) return editFloat(v.doubleValue());
        return editPart(mant, v);
    }

    public String edit(double v) {
        if (kind == Kind.FLOAT) return editFloat(v);
        if (Double.isNaN(v) || Double.isInfinite(v)) throw RT.signal("CONVERSION", "cannot edit " + v);
        return editPart(mant, BigDecimal.valueOf(v));
    }

    private String editFloat(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x)) throw RT.signal("CONVERSION", "cannot edit " + x);
        int ip = mant.p - mant.q;
        BigDecimal m;
        long e;
        if (x == 0) {
            m = BigDecimal.ZERO;
            e = 0;
        } else {
            BigDecimal bd = new BigDecimal(x).round(new MathContext(mant.p, RoundingMode.HALF_UP));
            // bd = m * 10^e with ip digits before the point of m
            e = bd.precision() - bd.scale() - ip;
            m = bd.movePointLeft((int) e);
        }
        BigInteger lim = BigInteger.TEN.pow(exp.p);
        if (BigInteger.valueOf(Math.abs(e)).compareTo(lim) >= 0 && !Conds.noSize())
            throw RT.signal("SIZE", "exponent " + e + " does not fit the picture '" + text + "'");
        return editPart(mant, m) + (expChar == 'E' ? "E" : "") + editPart(exp, BigDecimal.valueOf(e));
    }

    private static char symbol(char c, boolean neg) {
        switch (c) {
            case '$': return '$';
            case '+': return neg ? ' ' : '+';
            case '-': return neg ? '-' : ' ';
            default: return neg ? '-' : '+'; // S
        }
    }

    private static String editPart(Part pt, BigDecimal v) {
        boolean neg = v.signum() < 0;
        BigDecimal a = v.abs().setScale(pt.q, RoundingMode.DOWN);
        boolean zero = a.signum() == 0;
        if (zero) neg = false;
        String digits = a.unscaledValue().toString();
        if (digits.length() > pt.p) digits = digits.substring(digits.length() - pt.p);
        digits = "0".repeat(pt.p - digits.length()) + digits;
        char fill = pt.star ? '*' : ' ';
        // a zero value with only suppressing digit positions: all fill (the point stays with *)
        if (zero && !pt.hasNine) {
            boolean suppressAll = true;
            for (El el : pt.els) if (el.tk == Tk.DIGIT && el.c == '9') suppressAll = false;
            if (suppressAll) {
                StringBuilder b = new StringBuilder();
                for (El el : pt.els) {
                    if (el.tk == Tk.CRDB) b.append("  ");
                    else if (el.tk == Tk.POINT) continue;
                    else if (el.tk == Tk.SIGN && el.c != '$') b.append(symbol(el.c, false) == ' ' ? fill : symbol(el.c, false));
                    else if (pt.star && el.tk == Tk.INSERT && el.c == '.') b.append('.');
                    else b.append(fill);
                }
                return b.toString();
            }
        }
        char[] out = new char[pt.len];
        int pos = 0, di = 0, lastBlank = -1;
        boolean started = false;
        char pending = 0;
        boolean ninesAfterPoint = false;
        for (int i = 0; i < pt.els.size(); i++) {
            El el = pt.els.get(i);
            if (el.tk == Tk.POINT) {
                for (int j = i + 1; j < pt.els.size(); j++) {
                    El x = pt.els.get(j);
                    if (x.tk == Tk.DIGIT && x.c == '9') ninesAfterPoint = true;
                }
            }
        }
        for (El el : pt.els) {
            switch (el.tk) {
                case DIGIT: {
                    char d = digits.charAt(di++);
                    if (el.c == 'Y') {
                        if (d != '0' && !started) {
                            if (pending != 0 && lastBlank >= 0) out[lastBlank] = symbol(pending, neg);
                            pending = 0;
                            started = true;
                        }
                        out[pos++] = d == '0' ? ' ' : d;
                    } else if (el.c == '9' || started || d != '0') {
                        if (!started && pending != 0 && lastBlank >= 0) out[lastBlank] = symbol(pending, neg);
                        pending = 0;
                        started = true;
                        out[pos++] = d;
                    } else {
                        out[pos++] = el.c == '*' ? '*' : ' ';
                    }
                    break;
                }
                case DRIFT_FIRST:
                    pending = el.c;
                    lastBlank = pos;
                    out[pos++] = ' ';
                    break;
                case DRIFT_DIGIT: {
                    char d = digits.charAt(di++);
                    if (started || d != '0') {
                        if (!started && pending != 0) out[lastBlank] = symbol(pending, neg);
                        pending = 0;
                        started = true;
                        out[pos++] = d;
                    } else {
                        lastBlank = pos;
                        out[pos++] = ' ';
                    }
                    break;
                }
                case POINT:
                    if (!started && (!zero || ninesAfterPoint)) {
                        if (pending != 0 && lastBlank >= 0) out[lastBlank] = symbol(pending, neg);
                        pending = 0;
                        started = true;
                    }
                    break;
                case INSERT:
                    if (started) {
                        out[pos++] = el.c == 'B' ? ' ' : el.c;
                    } else {
                        if (pending != 0) lastBlank = pos;
                        out[pos++] = pending != 0 ? ' ' : fill;
                    }
                    break;
                case SIGN:
                    out[pos++] = symbol(el.c, neg);
                    break;
                case OVERPUNCH: {
                    char d = digits.charAt(di++);
                    if (!started && pending != 0 && lastBlank >= 0) out[lastBlank] = symbol(pending, neg);
                    pending = 0;
                    started = true;
                    boolean punch = el.c == 'T' || (el.c == 'I') != neg;
                    out[pos++] = punch ? overpunch(d, neg) : d;
                    break;
                }
                case CRDB:
                    if (neg) {
                        out[pos++] = el.c;
                        out[pos++] = el.c == 'C' ? 'R' : 'B';
                    } else {
                        out[pos++] = ' ';
                        out[pos++] = ' ';
                    }
                    break;
            }
        }
        if (pending != 0 && !zero && lastBlank >= 0) out[lastBlank] = symbol(pending, neg);
        return new String(out);
    }

    // ------------------------------------------------------------------ assignment

    /** a value stored into a FIXED pictured variable: truncated to the picture's scale; SIZE if too big */
    public BigDecimal fit(BigDecimal v) {
        BigDecimal t = v.setScale(q, RoundingMode.DOWN);
        if (t.unscaledValue().abs().toString().length() > p && t.signum() != 0 && !Conds.noSize())
            throw RT.signal("SIZE", v.toPlainString() + " does not fit PICTURE '" + text + "' (" + (p - q) + " integer digits)");
        return t;
    }

    /** a value stored into a character-pictured variable: each character must match */
    public String check(String s) {
        for (int i = 0; i < text.length(); i++) {
            char c = i < s.length() ? s.charAt(i) : ' ';
            char k = text.charAt(i);
            boolean ok = k == 'X' || (k == 'A' ? Character.isLetter(c) || c == ' ' : Character.isDigit(c) || c == ' ');
            if (!ok) {
                RT.CondInfo ci = new RT.CondInfo("CONVERSION", 612); // ONSOURCE and ONCHAR, as for any conversion
                ci.onsource = s;
                ci.charPos = Math.min(i, Math.max(0, s.length() - 1));
                ci.onchar = s.isEmpty() ? " " : String.valueOf(s.charAt(ci.charPos));
                RT.pendingInfo.set(ci);
                throw RT.signal("CONVERSION", "'" + s + "' does not match PICTURE '" + text + "' (position " + (i + 1) + ")");
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ de-editing

    /** the number an edited field represents, as a PL/I constant ("-12.50", "1.5E+3") */
    public String deedit(String s) {
        if (s.length() < len) s = s + " ".repeat(len - s.length());
        if (kind == Kind.FIXED) return deeditPart(mant, s, 0);
        int at = mant.len;
        String m = deeditPart(mant, s, 0);
        if (expChar == 'E') {
            if (Character.toUpperCase(s.charAt(at)) != 'E') throw bad(s);
            at++;
        }
        return m + "E" + deeditPart(exp, s, at);
    }

    private RuntimeException bad(String s) {
        if (QUIET.get() != null) return new IllegalArgumentException(s);
        return RT.signal("CONVERSION", "'" + s + "' does not match PICTURE '" + text + "'");
    }

    private static final ThreadLocal<Boolean> QUIET = new ThreadLocal<>();

    /** VALID: whether s is an edited value of this picture (no condition is raised) */
    public boolean valid(String s) {
        QUIET.set(Boolean.TRUE);
        try {
            deedit(s);
            return true;
        } catch (RuntimeException e) {
            return false;
        } finally {
            QUIET.remove();
        }
    }

    private String deeditPart(Part pt, String s, int at) {
        StringBuilder b = new StringBuilder();
        boolean neg = false;
        int pos = at;
        for (El el : pt.els) {
            char c = s.charAt(pos);
            switch (el.tk) {
                case DIGIT:
                case DRIFT_DIGIT:
                    if (Character.isDigit(c)) b.append(c);
                    else if (c == ' ' || c == '*' || (el.tk == Tk.DRIFT_DIGIT && (c == '$' || c == '+' || c == '-'))) {
                        if (c == '-') neg = true;
                        b.append('0');
                    } else throw bad(s);
                    pos++;
                    break;
                case OVERPUNCH:
                    // a digit, or a digit with its sign overpunched (either sign is read, whatever the letter)
                    if (Character.isDigit(c)) b.append(c);
                    else if (c == '{') b.append('0');
                    else if (c == '}') { b.append('0'); neg = true; }
                    else if (c >= 'A' && c <= 'I') b.append((char) ('1' + c - 'A'));
                    else if (c >= 'J' && c <= 'R') { b.append((char) ('1' + c - 'J')); neg = true; }
                    else throw bad(s);
                    pos++;
                    break;
                case POINT:
                    b.append('.');
                    break;
                case CRDB:
                    if (s.regionMatches(true, pos, el.c == 'C' ? "CR" : "DB", 0, 2)) neg = true;
                    else if (!s.startsWith("  ", pos)) throw bad(s);
                    pos += 2;
                    break;
                case DRIFT_FIRST:
                case SIGN:
                    if (c == '-') neg = true;
                    else if (c != ' ' && c != '+' && c != '$' && c != '*') throw bad(s);
                    pos++;
                    break;
                default:
                    pos++;
            }
        }
        String r = b.toString();
        if (r.startsWith(".")) r = "0" + r;
        if (r.endsWith(".")) r = r + "0";
        return (neg ? "-" : "") + r;
    }
}
