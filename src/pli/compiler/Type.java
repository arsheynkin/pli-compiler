package pli.compiler;

/**
 * Data types, as the code generator sees them.
 *
 * <ul>
 *   <li>BIN  - FIXED BINARY, and FIXED DECIMAL with no fraction digits: JVM long</li>
 *   <li>DEC  - FIXED DECIMAL(p,q) with q &gt; 0 (or a "dynamic" scale after division): BigDecimal</li>
 *   <li>FLT  - FLOAT: JVM double</li>
 *   <li>CHAR - CHARACTER(n) [VARYING]: String</li>
 *   <li>BIT  - BIT(n): String of '0'/'1'</li>
 *   <li>BOOL - result of a comparison (behaves as BIT(1)): JVM int</li>
 *   <li>PTR  - POINTER and OFFSET: a reference to a pli.runtime.Rec (or to a variable's storage)</li>
 *   <li>EVENT, TASK, AREA - references to pli.runtime.Event / Task / Area</li>
 *   <li>FILE - a reference to a pli.runtime.PFile; ENTRY - a reference to a pli.runtime.Entry</li>
 *   <li>JOBJ - HANDLE JAVA('class'): a reference to a Java object of that class (or null)</li>
 * </ul>
 */
final class Type {
    enum Kind { BIN, DEC, FLT, CPLX, CHAR, BIT, BOOL, PTR, EVENT, TASK, AREA, FILE, ENTRY, LABEL, JOBJ, VOID }

    final Kind kind;
    /** precision: digits for DEC/FLT-decimal display, bits for BIN */
    final int prec;
    /** scale for DEC; -1 means dynamic (result of division) */
    final int scale;
    /** length for CHAR/BIT; -1 means '*' (parameter takes length of argument) */
    final int len;
    final boolean varying;
    /** for BIN: declared as DECIMAL (affects nothing but messages) */
    final boolean decimalBase;
    /** PICTURE (normalized), or null */
    final String pic;
    /** CHAR: WIDE (WIDECHAR), GRAPHIC, UCHAR or VARZ (VARYINGZ) */
    final int flags;
    /** UCHAR: UTF-8 text, 4 bytes of storage a character (held here as a Java string; lengths count code points) */
    static final int UCHAR = 32;
    static final int WIDE = 1, GRAPHIC = 2, VARZ = 4;
    /** UNSIGNED FIXED BINARY: stored in fewer bytes (BIN(8) in one), and read back without a sign */
    static final int UNSIGNED = 8;
    /** FLOAT BINARY(p) with p <= 21: IBM holds it in 4 bytes (short floating point) */
    static final int SHORT = 16;
    /** an ORDINAL (BIN: an Ordinal) or a HANDLE (PTR: the name of its structure type), or null */
    final Object tag;

    /** a DEFINE ORDINAL: its name, and its members with their values */
    static final class Ordinal {
        final String name;
        final java.util.List<String> names = new java.util.ArrayList<>();
        final java.util.List<Long> values = new java.util.ArrayList<>();
        int prec = 15;
        boolean signed;

        Ordinal(String name) { this.name = name; }

        long first() { return values.get(0); }

        long last() { return values.get(values.size() - 1); }

        /** "value=NAME;" for each member, for the run time */
        String table() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < names.size(); i++) sb.append(values.get(i)).append('=').append(names.get(i)).append(';');
            return sb.toString();
        }
    }

    private Type(Kind k, int prec, int scale, int len, boolean varying, boolean decimalBase) {
        this(k, prec, scale, len, varying, decimalBase, null);
    }

    private Type(Kind k, int prec, int scale, int len, boolean varying, boolean decimalBase, String pic) {
        this(k, prec, scale, len, varying, decimalBase, pic, 0, null);
    }

    private Type(Kind k, int prec, int scale, int len, boolean varying, boolean decimalBase, String pic, int flags, Object tag) {
        this.flags = flags;
        this.tag = tag;
        this.pic = pic;
        this.kind = k;
        this.prec = prec;
        this.scale = scale;
        this.len = len;
        this.varying = varying;
        this.decimalBase = decimalBase;
    }

    static final Type VOID = new Type(Kind.VOID, 0, 0, 0, false, false);
    static final Type BOOL = new Type(Kind.BOOL, 1, 0, 1, false, false);
    static final Type BIN31 = bin(31);
    static final Type BIN15 = bin(15);
    static final Type FLT6 = flt(6);
    static final Type FLT16 = flt(16);
    static final Type CHARVAR = chr(32767, true);
    static final Type DECDYN = dec(31, -1);
    static final Type PTR = new Type(Kind.PTR, 0, 0, 0, false, false);
    static final Type EVENT = new Type(Kind.EVENT, 0, 0, 0, false, false);
    static final Type TASK = new Type(Kind.TASK, 0, 0, 0, false, false);
    static final Type FILE = new Type(Kind.FILE, 0, 0, 0, false, false);
    static final Type ENTRY = new Type(Kind.ENTRY, 0, 0, 0, false, false);
    static final Type LABEL = new Type(Kind.LABEL, 0, 0, 0, false, false);

    /** type of the EMPTY() built-in: the only value that can be assigned to an AREA */
    static final Type EMPTY_AREA = new Type(Kind.AREA, 0, 0, -1, false, false);

    /** AREA(size); size -1 means AREA(*) */
    static Type area(int size) { return new Type(Kind.AREA, 0, 0, size, false, false); }

    static Type bin(int prec) { return new Type(Kind.BIN, prec, 0, 0, false, false); }

    /** UNSIGNED FIXED BIN(64): its long holds values from 2**63 up as negative numbers, so it is read as unsigned */
    boolean u64() { return kind == Kind.BIN && (flags & UNSIGNED) != 0 && prec >= 64; }

    static Type binUnsigned(int prec) { return new Type(Kind.BIN, prec, 0, 0, false, false, null, UNSIGNED, null); }

    static Type fixedDec(int prec) { return new Type(Kind.BIN, prec, 0, 0, false, true); }

    static Type dec(int prec, int scale) { return new Type(Kind.DEC, prec, scale, 0, false, true); }

    /** prec is in decimal digits */
    static Type flt(int prec) { return new Type(Kind.FLT, prec, 0, 0, false, false); }

    static Type fltShort(int prec) { return new Type(Kind.FLT, prec, 0, 0, false, false, null, SHORT, null); }

    static Type chr(int len, boolean varying) { return new Type(Kind.CHAR, 0, 0, len, varying, false); }

    /** CHAR with flags WIDE / GRAPHIC / VARZ */
    static Type chr(int len, boolean varying, int flags) {
        return new Type(Kind.CHAR, 0, 0, len, varying || (flags & VARZ) != 0, false, null, flags, null);
    }

    /** the same string type with another length */
    Type withLen(int n) { return new Type(kind, prec, scale, n, varying, decimalBase, null, flags, null); }

    boolean wide() { return (flags & (WIDE | GRAPHIC)) != 0; }

    boolean uchar() { return kind == Kind.CHAR && (flags & UCHAR) != 0; }

    /** an ORDINAL type */
    static Type ordinal(Ordinal o) {
        int p = o.prec;
        return new Type(Kind.BIN, p, 0, 0, false, false, null, 0, o);
    }

    Ordinal ord() { return tag instanceof Ordinal ? (Ordinal) tag : null; }

    /** a HANDLE of the structure type named t */
    static Type handle(String t) { return new Type(Kind.PTR, 0, 0, 0, false, false, null, 0, t); }

    String handleOf() { return kind == Kind.PTR && tag instanceof String ? (String) tag : null; }

    /** HANDLE JAVA('class'): a Java object; cls is the class's binary name (java.util.Map$Entry) */
    static Type jobj(String cls) { return new Type(Kind.JOBJ, 0, 0, 0, false, false, null, 0, cls); }

    static final Type JOBJECT = jobj("java.lang.Object");

    /** the type of NULL() and SYSNULL(): a POINTER that may also be assigned to a HANDLE JAVA */
    static final Type NULL_PTR = new Type(Kind.PTR, 0, 0, 0, false, false, null, 0, new Object() {
        @Override
        public String toString() { return "NULL"; }
    });

    boolean isNullPtr() { return this == NULL_PTR; }

    /** the Java class of a HANDLE JAVA type, or null */
    String javaClass() { return kind == Kind.JOBJ ? (String) tag : null; }

    /** the type of a PICTURE: FIXED DEC(p,q), FLOAT DEC(p) or CHAR(n), held with the picture */
    static Type picture(pli.runtime.Pic p) {
        switch (p.kind) {
            case FIXED: return new Type(Kind.DEC, p.p, p.q, 0, false, true, p.text);
            case FLOAT: return new Type(Kind.FLT, Math.max(p.p, 1), 0, 0, false, false, p.text);
            default: return new Type(Kind.CHAR, 0, 0, p.len, false, false, p.text);
        }
    }

    /** a numeric picture: its value is a number, its character form the edited value */
    boolean numericPic() { return pic != null && kind != Kind.CHAR; }

    /** the same type without a picture */
    Type unpictured() { return pic == null && tag == null || kind == Kind.JOBJ ? this : new Type(kind, prec, scale, len, varying, decimalBase, null, flags, null); }

    static Type bit(int len) { return new Type(Kind.BIT, 0, 0, len, false, false); }

    /** BIT(len) VARYING */
    static Type bitVar(int len) { return new Type(Kind.BIT, 0, 0, len, true, false); }

    /** FIXED BINARY(p,q) with q != 0: held as a decimal of scale max(q,0) that is a multiple of 2**-q */
    static final class BinScale {
        final int p, q;

        BinScale(int p, int q) {
            this.p = p;
            this.q = q;
        }

        @Override
        public boolean equals(Object o) { return o instanceof BinScale && ((BinScale) o).p == p && ((BinScale) o).q == q; }

        @Override
        public int hashCode() { return p * 131 + q; }
    }

    static Type binScaled(int p, int q) {
        int digits = Math.min(31, Math.max(1 + (int) Math.ceil(p / 3.32), Math.max(q, 0) + 1));
        return new Type(Kind.DEC, digits, Math.max(q, 0), 0, false, false, null, 0, new BinScale(p, q));
    }

    BinScale binScale() { return tag instanceof BinScale ? (BinScale) tag : null; }

    boolean isNumeric() { return kind == Kind.BIN || kind == Kind.DEC || kind == Kind.FLT; }

    boolean isString() { return kind == Kind.CHAR || kind == Kind.BIT; }

    boolean isBitLike() { return kind == Kind.BIT || kind == Kind.BOOL; }

    /** Problem data (arithmetic or string), as opposed to program-control data or no value. */
    boolean isData() { return isNumeric() || isString() || kind == Kind.BOOL || kind == Kind.CPLX; }

    /** COMPLEX: FIXED (parts truncated to scale on assignment) or FLOAT */
    boolean cplxFixed() { return kind == Kind.CPLX && len == 1; }

    /** COMPLEX with the given real-part precision: FIXED with scale q, or FLOAT */
    static Type cplx(int prec, int q, boolean fixed) {
        return new Type(Kind.CPLX, prec, fixed ? Math.max(q, 0) : 0, fixed ? 1 : 0, false, false);
    }

    /** the complex type with this real type for its parts */
    static Type cplxOf(Type real) {
        switch (real.kind) {
            case CPLX: return real;
            case BIN: return cplx(real.prec, 0, true);
            case DEC: return real.scale < 0 ? cplx(16, 0, false) : cplx(real.prec, real.scale, true);
            case FLT: return cplx(real.prec, 0, false);
            default: return cplx(16, 0, false);
        }
    }

    /** the type of the real (or imaginary) part of a complex type */
    Type partType() {
        if (kind != Kind.CPLX) return this;
        if (!cplxFixed()) return flt(prec);
        return scale > 0 ? dec(31, scale) : bin(31);
    }

    /** Held as a reference to a run-time object (POINTER, EVENT, TASK, AREA). */
    boolean isObject() {
        return kind == Kind.PTR || kind == Kind.EVENT || kind == Kind.TASK || kind == Kind.AREA || kind == Kind.FILE
                || kind == Kind.ENTRY || kind == Kind.LABEL || kind == Kind.JOBJ;
    }

    /** Approximate storage size in bytes of one value of this type (used for AREA accounting). */
    int bytes() {
        if (pic != null && kind != Kind.CHAR) return pli.runtime.Pic.of(pic).len;
        switch (kind) {
            case BIN:
                if (decimalBase) return (prec + 2) / 2;
                if ((flags & UNSIGNED) != 0) return prec <= 8 ? 1 : prec <= 16 ? 2 : prec <= 32 ? 4 : 8;
                return prec <= 7 ? 1 : prec <= 15 ? 2 : prec <= 31 ? 4 : 8;
            case DEC:
                if (binScale() != null) return binScale().p <= 7 ? 1 : binScale().p <= 15 ? 2 : binScale().p <= 31 ? 4 : 8;
                return (prec + 2) / 2;
            case FLT: return prec <= 6 ? 4 : prec <= 16 ? 8 : 16;
            case CPLX: return 16;
            case CHAR: {
                int w = wide() ? 2 : uchar() ? 4 : 1; // VARYINGZ: then a null character (UCHAR: a '00'x)
                return Math.max(len, 0) * w + ((flags & VARZ) != 0 ? (uchar() ? 1 : w) : varying ? 2 : 0);
            }
            case BIT: return (Math.max(len, 0) + 7) / 8 + (varying ? 2 : 0);
            case BOOL: return 1;
            case PTR: return Resolver.MAP_IBM.get() ? 4 : 8; // with IBM's mapping, a 31-bit pointer, as on z/OS
            case AREA: return Math.max(len, 0) + 16;
            default: return 16;
        }
    }

    /** JVM descriptor of the value representation. */
    String desc() {
        switch (kind) {
            case BIN: return "J";
            case FLT: return "D";
            case DEC: return "Ljava/math/BigDecimal;";
            case CHAR:
            case BIT: return "Ljava/lang/String;";
            case BOOL: return "I";
            case CPLX: case PTR: case EVENT: case TASK: case AREA: case FILE: case ENTRY: case LABEL: case JOBJ: return "Ljava/lang/Object;";
            default: return "V";
        }
    }

    /** JVM descriptor of a one-element "cell" holding a variable of this type. */
    String cellDesc() {
        switch (kind) {
            case BIN: return "[J";
            case FLT: return "[D";
            case DEC: return "[Ljava/math/BigDecimal;";
            case CPLX: case PTR: case EVENT: case TASK: case AREA: case FILE: case ENTRY: case LABEL: case JOBJ: return "[Ljava/lang/Object;";
            default: return "[Ljava/lang/String;";
        }
    }

    int slots() { return (kind == Kind.BIN || kind == Kind.FLT) ? 2 : 1; }

    /** Element kind code used by the run-time array helpers. */
    int arrKind() {
        switch (kind) {
            case BIN: return 0;
            case FLT: return 1;
            case DEC: return 3;
            case BIT: return 4;
            case CPLX: case PTR: case EVENT: case TASK: case AREA: case FILE: case ENTRY: case LABEL: case JOBJ: return 5;
            default: return 2;
        }
    }

    /** Same JVM representation and same storage attributes: may be passed by reference. */
    boolean sameStorage(Type o) {
        if (kind != o.kind) return false;
        if (!java.util.Objects.equals(pic, o.pic)) return false;
        if (tag != o.tag && !java.util.Objects.equals(tag, o.tag)) return false;
        switch (kind) {
            case DEC: return scale == o.scale;
            case CHAR: return len == o.len && varying == o.varying;
            case BIT: return len == o.len && varying == o.varying;
            default: return true;
        }
    }

    /**
     * Linkage signature of a parameter of this type: what caller and callee must agree on when a
     * procedure is called from another compilation unit. A '*' length matches any length.
     */
    String linkSig() {
        switch (kind) {
            case BIN: return "B";
            case FLT: return "F";
            case CPLX: return "X";
            case DEC: return binScale() != null ? "S" + binScale().p + "," + binScale().q : "D" + scale;
            case CHAR: return (wide() ? "W" : uchar() ? "U" : "C") + (len < 0 ? "*" : String.valueOf(len)) + ((flags & VARZ) != 0 ? "Z" : varying ? "V" : "");
            case BIT: return "T" + (len < 0 ? "*" : String.valueOf(len)) + (varying ? "V" : "");
            case BOOL: return "T1";
            case PTR: return "P";
            case EVENT: return "EV";
            case TASK: return "TK";
            case AREA: return "AR";
            case FILE: return "FI";
            case ENTRY: return "EN";
            case LABEL: return "LB";
            case JOBJ: return "J" + tag;
            default: return "?";
        }
    }

    @Override
    public String toString() {
        if (pic != null) return "PICTURE '" + pic + "'";
        if (ord() != null) return "ORDINAL " + ord().name;
        if (handleOf() != null) return "HANDLE " + handleOf();
        if (binScale() != null) return "FIXED BIN(" + binScale().p + "," + binScale().q + ")";
        if (kind == Kind.CHAR && flags != 0)
            return ((flags & GRAPHIC) != 0 ? "GRAPHIC" : (flags & WIDE) != 0 ? "WIDECHAR" : (flags & UCHAR) != 0 ? "UCHAR" : "CHAR") + "(" + (len < 0 ? "*" : String.valueOf(len)) + ")"
                    + ((flags & VARZ) != 0 ? " VARYINGZ" : varying ? " VARYING" : "");
        switch (kind) {
            case BIN: return decimalBase ? "FIXED DEC(" + prec + ")" : "FIXED BIN(" + prec + ")";
            case DEC: return scale < 0 ? "FIXED DEC" : "FIXED DEC(" + prec + "," + scale + ")";
            case FLT: return "FLOAT DEC(" + prec + ")";
            case CPLX: return cplxFixed() ? "COMPLEX FIXED DEC(" + Math.min(prec, 31) + "," + scale + ")" : "COMPLEX FLOAT DEC(" + prec + ")";
            case CHAR: return "CHAR(" + (len < 0 ? "*" : String.valueOf(len)) + ")" + (varying ? " VARYING" : "");
            case BIT: return "BIT(" + (len < 0 ? "*" : String.valueOf(len)) + ")" + (varying ? " VARYING" : "");
            case BOOL: return "BIT(1)";
            case PTR: return "POINTER";
            case EVENT: return "EVENT";
            case TASK: return "TASK";
            case AREA: return len < 0 ? "AREA" : "AREA(" + len + ")";
            case FILE: return "FILE";
            case ENTRY: return "ENTRY";
            case LABEL: return "LABEL";
            case JOBJ: return "HANDLE JAVA('" + tag + "')";
            default: return "no value";
        }
    }

    /** "a FIXED BIN(31)", "an ENTRY": the type's name with its article, for messages */
    static String an(Object t) {
        String s = String.valueOf(t);
        return ("AEIOU".indexOf(s.isEmpty() ? 'X' : Character.toUpperCase(s.charAt(0))) >= 0 ? "an " : "a ") + s;
    }
}
