package pli.ide;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Evaluates the debugger's watch expressions: a subset of PL/I expressions over the variables of
 * the stopped program. Names (qualified, possibly partly: X for PT.X), subscripts (A(I+1),
 * PT(2).X), + - * / **, prefix - and ^, || , comparisons, & and |, constants ('text', '101'B,
 * numbers), and the built-in functions LENGTH, SUBSTR, INDEX, ABS, MOD, MAX, MIN, SQRT, TRIM,
 * UPPERCASE, LOWERCASE, HBOUND, LBOUND, DIM, SUM, PROD, ALL, ANY.
 */
final class WatchEval {
    /** where the values come from (the debugger, reading the stopped program) */
    interface Env {
        /** the variable (or structure) a qualified name designates; throws Failure if none or ambiguous */
        Ref resolve(List<String> names);
        /** a scalar's value, or an element's (subs null for a scalar) */
        String raw(Ref r, long[] subs);
        /** a whole array's elements */
        List<String> rawAll(Ref r);
        /** a variable, an array or a structure shown as the Variables view shows it */
        String show(Ref r);
    }

    /** a resolved name: an elementary variable or array, or a structure */
    static final class Ref {
        String qual, type, shape;
        int size;
        boolean structure, array;
        Object handle;
        /** for a structure: its members' qualified names */
        List<String> members;
    }

    static final class Failure extends RuntimeException {
        Failure(String m) { super(m); }
    }

    /** a value: an exact number, a float, a character or bit string, or something only shown */
    static final class V {
        final char kind; // N exact number, F float, C char, T bit, O other (display only)
        final BigDecimal num;
        final double flt;
        final String str;

        private V(char kind, BigDecimal num, double flt, String str) {
            this.kind = kind;
            this.num = num;
            this.flt = flt;
            this.str = str;
        }

        static V num(BigDecimal b) { return new V('N', b, 0, null); }
        static V flt(double d) { return new V('F', null, d, null); }
        static V chr(String s) { return new V('C', null, 0, s); }
        static V bit(String s) { return new V('T', null, 0, s); }
        static V bool(boolean b) { return bit(b ? "1" : "0"); }
        static V other(String s) { return new V('O', null, 0, s); }

        static V parse(String raw) {
            if (raw == null || raw.length() < 2) throw new Failure("no value");
            String v = raw.substring(2);
            switch (raw.charAt(0)) {
                case 'L': case 'B': return num(new BigDecimal(v));
                case 'D': return flt(Double.parseDouble(v));
                case 'C': return chr(v);
                case 'T': return bit(v);
                case 'N': throw new Failure(v.isEmpty() ? "it has no value yet" : v);
                default: return other(v);
            }
        }

        boolean numeric() { return kind == 'N' || kind == 'F'; }

        double asDouble() {
            if (kind == 'N') return num.doubleValue();
            if (kind == 'F') return flt;
            return toNumber(this).asDouble();
        }

        boolean truth() {
            if (kind == 'T') return str.indexOf('1') >= 0;
            if (numeric()) return asDouble() != 0;
            throw new Failure("not a truth value: " + show());
        }

        String show() {
            switch (kind) {
                case 'N': {
                    BigDecimal b = num.stripTrailingZeros();
                    if (b.scale() < 0) b = b.setScale(0);
                    return b.toPlainString();
                }
                case 'F': return String.format(Locale.ROOT, "%.6E", flt);
                case 'C': return "'" + str.replace("'", "''") + "'";
                case 'T': return "'" + str + "'B";
                default: return str;
            }
        }

        String typeName() {
            switch (kind) {
                case 'N': return "FIXED";
                case 'F': return "FLOAT";
                case 'C': return "CHARACTER(" + str.length() + ")";
                case 'T': return "BIT(" + str.length() + ")";
                default: return "";
            }
        }
    }

    /** the outcome for one expression */
    static final class Result {
        final String value, type;
        final boolean error;

        Result(String value, String type, boolean error) {
            this.value = value;
            this.type = type;
            this.error = error;
        }
    }

    private final Env env;
    private String src;
    private int pos;

    WatchEval(Env env) { this.env = env; }

    Result evaluate(String expr) {
        try {
            src = expr;
            pos = 0;
            Node n = parseOr();
            skip();
            if (pos < src.length()) throw new Failure("unexpected '" + src.substring(pos) + "'");
            // a plain reference is shown exactly as the variables view shows it
            if (n instanceof RefNode) {
                RefNode r = (RefNode) n;
                Ref ref = env.resolve(r.names);
                if (r.subs.isEmpty()) return new Result(env.show(ref), ref.type, false);
                // an element: shown with the array's attributes, less its dimensions
                V v = element(r);
                return new Result(v.show(), ref.type.replaceAll(" DIMENSION\\([^)]*\\)", ""), false);
            }
            V v = eval(n);
            return new Result(v.show(), v.typeName(), false);
        } catch (Failure e) {
            return new Result(e.getMessage(), "", true);
        } catch (ArithmeticException e) {
            return new Result("arithmetic error: " + e.getMessage(), "", true);
        } catch (RuntimeException e) {
            return new Result("cannot evaluate: " + e, "", true);
        }
    }

    // ================================================================ breakpoint conditions

    /** whether a condition holds: a bit string with a 1 in it, or a number other than 0 */
    boolean test(String expr) {
        src = expr;
        pos = 0;
        Node n = parseOr();
        skip();
        if (pos < src.length()) throw new Failure("unexpected '" + src.substring(pos) + "'");
        return eval(n).truth();
    }

    /** what is wrong with an expression's syntax, or null (names are not looked up) */
    static String syntaxError(String expr) {
        WatchEval ev = new WatchEval(new Env() {
            public Ref resolve(List<String> names) { throw new Failure("no variables"); }
            public String raw(Ref r, long[] subs) { throw new Failure("no variables"); }
            public List<String> rawAll(Ref r) { throw new Failure("no variables"); }
            public String show(Ref r) { throw new Failure("no variables"); }
        });
        try {
            ev.src = expr;
            ev.pos = 0;
            ev.parseOr();
            ev.skip();
            if (ev.pos < expr.length()) return "unexpected '" + expr.substring(ev.pos) + "'";
            return null;
        } catch (Failure e) {
            return e.getMessage();
        }
    }

    // ================================================================ assignment (Set Value)

    /** what an assignment gives a value to: a variable, or an element of an array */
    static final class Target {
        Ref ref;
        /** the subscripts, or null for a scalar */
        long[] subs;
    }

    /** the target of an assignment: a plain reference such as N, PT.X or A(I+1) */
    Target target(String expr) {
        src = expr;
        pos = 0;
        Node n = parseOr();
        skip();
        if (pos < src.length()) throw new Failure("unexpected '" + src.substring(pos) + "'");
        if (!(n instanceof RefNode)) throw new Failure(expr + " is not a variable (only a variable or an array element can be set)");
        RefNode r = (RefNode) n;
        Target t = new Target();
        t.ref = env.resolve(r.names);
        if (t.ref.structure) throw new Failure(t.ref.qual + " is a structure: set its members one at a time");
        if (r.subs.isEmpty()) {
            if (t.ref.array) throw new Failure(t.ref.qual + " is an array: set one element, such as " + t.ref.qual + "(1)");
            return t;
        }
        if (!t.ref.array) throw new Failure(t.ref.qual + " is not an array");
        t.subs = new long[r.subs.size()];
        for (int i = 0; i < t.subs.length; i++) t.subs[i] = integer(eval(r.subs.get(i)), "a subscript");
        return t;
    }

    /** the value of an expression, as pli.runtime.Dbg.set takes it */
    String rawValue(String expr) {
        src = expr;
        pos = 0;
        Node n = parseOr();
        skip();
        if (pos < src.length()) throw new Failure("unexpected '" + src.substring(pos) + "'");
        V v = eval(n);
        switch (v.kind) {
            case 'N': return "N:" + v.num.toPlainString();
            case 'F': return "F:" + v.flt;
            case 'C': return "C:" + v.str;
            case 'T': return "T:" + v.str;
            default: return "O:" + v.str;
        }
    }

    // ================================================================ parsing

    private interface Node {}

    private static final class Const implements Node {
        final V v;

        Const(V v) { this.v = v; }
    }

    private static final class RefNode implements Node {
        final List<String> names = new ArrayList<>();
        final List<Node> subs = new ArrayList<>();
    }

    private static final class Call implements Node {
        final String name;
        final List<Node> args;

        Call(String name, List<Node> args) {
            this.name = name;
            this.args = args;
        }
    }

    private static final class Bin implements Node {
        final String op;
        final Node a, b;

        Bin(String op, Node a, Node b) {
            this.op = op;
            this.a = a;
            this.b = b;
        }
    }

    private static final class Un implements Node {
        final String op;
        final Node a;

        Un(String op, Node a) {
            this.op = op;
            this.a = a;
        }
    }

    private void skip() {
        while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) pos++;
    }

    private boolean eat(String s) {
        skip();
        if (src.startsWith(s, pos)) {
            pos += s.length();
            return true;
        }
        return false;
    }

    private boolean peek(String s) {
        skip();
        return src.startsWith(s, pos);
    }

    private Node parseOr() {
        Node a = parseAnd();
        while (!peek("||") && eat("|")) a = new Bin("|", a, parseAnd());
        return a;
    }

    private Node parseAnd() {
        Node a = parseCmp();
        while (eat("&")) a = new Bin("&", a, parseCmp());
        return a;
    }

    private Node parseCmp() {
        Node a = parseCat();
        for (String op : new String[] {"^=", "¬=", "<>", "<=", ">=", "^<", "^>", "=", "<", ">"}) {
            if (eat(op)) {
                String o = op.equals("¬=") || op.equals("<>") ? "^=" : op.equals("^<") ? ">=" : op.equals("^>") ? "<=" : op;
                return new Bin(o, a, parseCat());
            }
        }
        return a;
    }

    private Node parseCat() {
        Node a = parseAdd();
        while (eat("||")) a = new Bin("||", a, parseAdd());
        return a;
    }

    private Node parseAdd() {
        Node a = parseMul();
        while (true) {
            if (eat("+")) a = new Bin("+", a, parseMul());
            else if (eat("-")) a = new Bin("-", a, parseMul());
            else return a;
        }
    }

    private Node parseMul() {
        Node a = parsePow();
        while (true) {
            if (peek("**")) return a;
            if (eat("*")) a = new Bin("*", a, parsePow());
            else if (eat("/")) a = new Bin("/", a, parsePow());
            else return a;
        }
    }

    private Node parsePow() {
        Node a = parseUnary();
        if (eat("**")) return new Bin("**", a, parsePow());
        return a;
    }

    private Node parseUnary() {
        if (eat("-")) return new Un("-", parseUnary());
        if (eat("+")) return parseUnary();
        if (eat("^") || eat("¬")) return new Un("^", parseUnary());
        return parsePrimary();
    }

    private Node parsePrimary() {
        skip();
        if (pos >= src.length()) throw new Failure("the expression is incomplete");
        char c = src.charAt(pos);
        if (c == '(') {
            pos++;
            Node n = parseOr();
            if (!eat(")")) throw new Failure("a ')' is missing");
            return n;
        }
        if (c == '\'' || c == '"') {
            StringBuilder sb = new StringBuilder();
            pos++;
            while (true) {
                if (pos >= src.length()) throw new Failure("a string is not closed");
                char d = src.charAt(pos++);
                if (d == c) {
                    if (pos < src.length() && src.charAt(pos) == c) {
                        sb.append(c);
                        pos++;
                        continue;
                    }
                    break;
                }
                sb.append(d);
            }
            if (pos < src.length() && Character.toUpperCase(src.charAt(pos)) == 'B'
                    && (pos + 1 >= src.length() || !Character.isLetterOrDigit(src.charAt(pos + 1)))) {
                pos++;
                if (!sb.toString().matches("[01]*")) throw new Failure("a bit string has only 0s and 1s");
                return new Const(V.bit(sb.toString()));
            }
            return new Const(V.chr(sb.toString()));
        }
        if (Character.isDigit(c) || c == '.') {
            int s = pos;
            while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '.')) pos++;
            boolean flt = false;
            if (pos < src.length() && (src.charAt(pos) == 'E' || src.charAt(pos) == 'e')) {
                flt = true;
                pos++;
                if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            }
            String t = src.substring(s, pos);
            try {
                return new Const(flt ? V.flt(Double.parseDouble(t)) : V.num(new BigDecimal(t)));
            } catch (NumberFormatException e) {
                throw new Failure("not a number: " + t);
            }
        }
        if (isNameStart(c)) {
            RefNode r = new RefNode();
            r.names.add(name());
            if (peek("(")) {
                List<Node> args = args();
                // a built-in function, unless a variable has that name
                String up = r.names.get(0);
                if (BUILTINS.contains(up) && !isVariable(up)) {
                    if (peek(".")) throw new Failure(up + " is a built-in function");
                    return new Call(up, args);
                }
                r.subs.addAll(args);
            }
            while (peek(".") && !peekNumberAfterDot()) {
                eat(".");
                skip();
                if (pos >= src.length() || !isNameStart(src.charAt(pos))) throw new Failure("a name must follow '.'");
                r.names.add(name());
                if (peek("(")) r.subs.addAll(args());
            }
            if (r.names.size() == 1 && r.subs.isEmpty() && (r.names.get(0).equals("NULL") || r.names.get(0).equals("SYSNULL"))
                    && !isVariable(r.names.get(0)))
                return new Const(V.other("NULL"));
            return r;
        }
        throw new Failure("unexpected '" + c + "'");
    }

    private boolean peekNumberAfterDot() {
        return pos + 1 < src.length() && Character.isDigit(src.charAt(pos + 1));
    }

    private boolean isVariable(String name) {
        try {
            env.resolve(List.of(name));
            return true;
        } catch (Failure e) {
            return false;
        }
    }

    private List<Node> args() {
        eat("(");
        List<Node> l = new ArrayList<>();
        if (eat(")")) return l;
        do {
            if (eat("*")) l.add(new Const(V.other("*")));
            else l.add(parseOr());
        } while (eat(","));
        if (!eat(")")) throw new Failure("a ')' is missing");
        return l;
    }

    private static boolean isNameStart(char c) { return Character.isLetter(c) || c == '_' || c == '#' || c == '@' || c == '$'; }

    private String name() {
        int s = pos;
        while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || "_#@$".indexOf(src.charAt(pos)) >= 0)) pos++;
        return src.substring(s, pos).toUpperCase(Locale.ROOT);
    }

    private static final java.util.Set<String> BUILTINS = java.util.Set.of("LENGTH", "SUBSTR", "INDEX", "ABS", "MOD", "MAX", "MIN",
            "SQRT", "TRIM", "UPPERCASE", "LOWERCASE", "HBOUND", "LBOUND", "DIM", "SUM", "PROD", "ALL", "ANY", "FLOOR", "CEIL",
            "TRUNC", "ROUND", "SIGN", "REVERSE");

    // ================================================================ evaluating

    private V eval(Node n) {
        if (n instanceof Const) {
            V v = ((Const) n).v;
            if (v.kind == 'O' && v.str.equals("*")) throw new Failure("* is only allowed as an argument of HBOUND and its kind");
            return v;
        }
        if (n instanceof RefNode) return element((RefNode) n);
        if (n instanceof Un) {
            Un u = (Un) n;
            V a = eval(u.a);
            if (u.op.equals("^")) {
                if (a.kind == 'T') {
                    StringBuilder sb = new StringBuilder();
                    for (char ch : a.str.toCharArray()) sb.append(ch == '1' ? '0' : '1');
                    return V.bit(sb.toString());
                }
                return V.bool(!a.truth());
            }
            a = toNumber(a);
            return a.kind == 'N' ? V.num(a.num.negate()) : V.flt(-a.flt);
        }
        if (n instanceof Bin) return binary((Bin) n);
        return call((Call) n);
    }

    private V element(RefNode r) {
        Ref ref = env.resolve(r.names);
        if (ref.structure) throw new Failure(ref.qual + " is a structure: give one of its members");
        if (r.subs.isEmpty()) {
            if (ref.array) throw new Failure(ref.qual + " is an array: give subscripts, or use SUM, HBOUND...");
            return V.parse(env.raw(ref, null));
        }
        if (!ref.array) throw new Failure(ref.qual + " is not an array");
        long[] subs = new long[r.subs.size()];
        for (int i = 0; i < subs.length; i++) subs[i] = integer(eval(r.subs.get(i)), "a subscript");
        return V.parse(env.raw(ref, subs));
    }

    static V toNumber(V v) {
        if (v.numeric()) return v;
        if (v.kind == 'T') return V.num(v.str.isEmpty() ? BigDecimal.ZERO : new BigDecimal(new java.math.BigInteger(v.str, 2)));
        if (v.kind == 'C') {
            String t = v.str.trim();
            try {
                if (t.matches("[-+]?[0-9]*\\.?[0-9]+")) return V.num(new BigDecimal(t));
                return V.flt(Double.parseDouble(t));
            } catch (NumberFormatException e) {
                throw new Failure("CONVERSION: '" + v.str + "' is not a number");
            }
        }
        throw new Failure("not a number: " + v.show());
    }

    private static long integer(V v, String what) {
        V n = toNumber(v);
        double d = n.asDouble();
        if (n.kind == 'N') return n.num.setScale(0, RoundingMode.DOWN).longValue();
        if (Double.isNaN(d)) throw new Failure(what + " is not a number");
        return (long) d;
    }

    private static String str(V v) {
        switch (v.kind) {
            case 'C': case 'T': return v.str;
            case 'N': return v.show();
            case 'F': return v.show();
            default: return v.str;
        }
    }

    private static final MathContext MC = new MathContext(31);

    private V binary(Bin b) {
        V x = eval(b.a), y = eval(b.b);
        switch (b.op) {
            case "|":
            case "&": {
                if (x.kind == 'T' && y.kind == 'T') {
                    int n = Math.max(x.str.length(), y.str.length());
                    String p = pad(x.str, n), q = pad(y.str, n);
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < n; i++) {
                        boolean u = p.charAt(i) == '1', w = q.charAt(i) == '1';
                        sb.append((b.op.equals("&") ? u && w : u || w) ? '1' : '0');
                    }
                    return V.bit(sb.toString());
                }
                return V.bool(b.op.equals("&") ? x.truth() && y.truth() : x.truth() || y.truth());
            }
            case "||":
                if (x.kind == 'T' && y.kind == 'T') return V.bit(x.str + y.str);
                return V.chr(str(x) + str(y));
            case "=": case "^=": case "<": case ">": case "<=": case ">=": {
                int c = compare(x, y);
                switch (b.op) {
                    case "=": return V.bool(c == 0);
                    case "^=": return V.bool(c != 0);
                    case "<": return V.bool(c < 0);
                    case ">": return V.bool(c > 0);
                    case "<=": return V.bool(c <= 0);
                    default: return V.bool(c >= 0);
                }
            }
            default:
                break;
        }
        x = toNumber(x);
        y = toNumber(y);
        if (x.kind == 'F' || y.kind == 'F' || b.op.equals("**") && (y.num == null || y.num.scale() > 0 && y.num.stripTrailingZeros().scale() > 0)) {
            double p = x.asDouble(), q = y.asDouble();
            switch (b.op) {
                case "+": return V.flt(p + q);
                case "-": return V.flt(p - q);
                case "*": return V.flt(p * q);
                case "/":
                    if (q == 0) throw new Failure("ZERODIVIDE");
                    return V.flt(p / q);
                default: return V.flt(Math.pow(p, q));
            }
        }
        BigDecimal p = x.num, q = y.num;
        switch (b.op) {
            case "+": return V.num(p.add(q));
            case "-": return V.num(p.subtract(q));
            case "*": return V.num(p.multiply(q));
            case "/":
                if (q.signum() == 0) throw new Failure("ZERODIVIDE");
                return V.num(p.divide(q, MC));
            default: {
                int e = q.intValueExact();
                if (e < 0) return V.flt(Math.pow(p.doubleValue(), e));
                if (e > 999) throw new Failure("the exponent is too large");
                return V.num(p.pow(e));
            }
        }
    }

    private static String pad(String s, int n) {
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < n) sb.append('0');
        return sb.toString();
    }

    private static int compare(V x, V y) {
        if (x.kind == 'C' && y.kind == 'C') {
            int n = Math.max(x.str.length(), y.str.length());
            return pad(x.str, n, ' ').compareTo(pad(y.str, n, ' '));
        }
        if (x.kind == 'T' && y.kind == 'T') {
            int n = Math.max(x.str.length(), y.str.length());
            return pad(x.str, n).compareTo(pad(y.str, n));
        }
        if (x.kind == 'O' || y.kind == 'O') return x.show().equals(y.show()) ? 0 : 1;
        V a = toNumber(x), b = toNumber(y);
        if (a.kind == 'N' && b.kind == 'N') return a.num.compareTo(b.num);
        return Double.compare(a.asDouble(), b.asDouble());
    }

    private static String pad(String s, int n, char c) {
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < n) sb.append(c);
        return sb.toString();
    }

    // ---------------------------------------------------------------- built-in functions

    private Ref arrayArg(Call c) {
        if (c.args.isEmpty() || !(c.args.get(0) instanceof RefNode) || !((RefNode) c.args.get(0)).subs.isEmpty())
            throw new Failure(c.name + " needs an array");
        Ref r = env.resolve(((RefNode) c.args.get(0)).names);
        if (!r.array) throw new Failure(r.qual + " is not an array");
        return r;
    }

    private V call(Call c) {
        List<Node> a = c.args;
        switch (c.name) {
            case "HBOUND": case "LBOUND": case "DIM": {
                Ref r = arrayArg(c);
                int d = a.size() > 1 ? (int) integer(eval(a.get(1)), "the dimension") : 1;
                String[] dims = r.shape.split(",");
                if (d < 1 || d > dims.length) throw new Failure(r.qual + " has " + dims.length + " dimension(s)");
                String[] lh = dims[d - 1].split(":");
                long lo = Long.parseLong(lh[0]), hi = Long.parseLong(lh[1]);
                return V.num(BigDecimal.valueOf(c.name.equals("HBOUND") ? hi : c.name.equals("LBOUND") ? lo : hi - lo + 1));
            }
            case "SUM": case "PROD": case "ALL": case "ANY": {
                Ref r = arrayArg(c);
                List<V> vals = new ArrayList<>();
                for (String s : env.rawAll(r)) vals.add(V.parse(s));
                if (c.name.equals("ALL") || c.name.equals("ANY")) {
                    boolean all = true, any = false;
                    for (V v : vals) {
                        boolean t = v.truth();
                        all &= t;
                        any |= t;
                    }
                    return V.bool(c.name.equals("ALL") ? all : any);
                }
                V acc = V.num(c.name.equals("SUM") ? BigDecimal.ZERO : BigDecimal.ONE);
                for (V v : vals) {
                    V n = toNumber(v);
                    if (acc.kind == 'F' || n.kind == 'F') {
                        double p = acc.asDouble(), q = n.asDouble();
                        acc = V.flt(c.name.equals("SUM") ? p + q : p * q);
                    } else {
                        acc = V.num(c.name.equals("SUM") ? acc.num.add(n.num) : acc.num.multiply(n.num));
                    }
                }
                return acc;
            }
            default:
                break;
        }
        List<V> v = new ArrayList<>();
        for (Node n : a) v.add(eval(n));
        need(c, v, c.name.equals("SUBSTR") ? 2 : c.name.equals("INDEX") || c.name.equals("MOD") ? 2
                : c.name.equals("MAX") || c.name.equals("MIN") ? 1 : 1);
        switch (c.name) {
            case "LENGTH": return V.num(BigDecimal.valueOf(str(v.get(0)).length()));
            case "SUBSTR": {
                String s = str(v.get(0));
                long i = integer(v.get(1), "the position");
                long n = v.size() > 2 ? integer(v.get(2), "the length") : s.length() - i + 1;
                if (i < 1 || n < 0 || i - 1 + n > s.length()) throw new Failure("STRINGRANGE: SUBSTR(…, " + i + ", " + n + ") of a string of "
                        + s.length());
                String r = s.substring((int) i - 1, (int) (i - 1 + n));
                return v.get(0).kind == 'T' ? V.bit(r) : V.chr(r);
            }
            case "INDEX": return V.num(BigDecimal.valueOf(str(v.get(0)).indexOf(str(v.get(1))) + 1));
            case "UPPERCASE": return V.chr(str(v.get(0)).toUpperCase(Locale.ROOT));
            case "LOWERCASE": return V.chr(str(v.get(0)).toLowerCase(Locale.ROOT));
            case "TRIM": return V.chr(str(v.get(0)).trim());
            case "REVERSE": return V.chr(new StringBuilder(str(v.get(0))).reverse().toString());
            case "ABS": {
                V n = toNumber(v.get(0));
                return n.kind == 'N' ? V.num(n.num.abs()) : V.flt(Math.abs(n.flt));
            }
            case "SIGN": return V.num(BigDecimal.valueOf((long) Math.signum(toNumber(v.get(0)).asDouble())));
            case "SQRT": return V.flt(Math.sqrt(toNumber(v.get(0)).asDouble()));
            case "FLOOR": case "CEIL": case "TRUNC": {
                V n = toNumber(v.get(0));
                RoundingMode m = c.name.equals("FLOOR") ? RoundingMode.FLOOR : c.name.equals("CEIL") ? RoundingMode.CEILING : RoundingMode.DOWN;
                if (n.kind == 'N') return V.num(n.num.setScale(0, m));
                double d = n.flt;
                return V.flt(c.name.equals("FLOOR") ? Math.floor(d) : c.name.equals("CEIL") ? Math.ceil(d) : d < 0 ? Math.ceil(d) : Math.floor(d));
            }
            case "ROUND": {
                V n = toNumber(v.get(0));
                int d = v.size() > 1 ? (int) integer(v.get(1), "the number of digits") : 0;
                if (n.kind == 'N') return V.num(n.num.setScale(d, RoundingMode.HALF_UP));
                return V.flt(BigDecimal.valueOf(n.flt).setScale(d, RoundingMode.HALF_UP).doubleValue());
            }
            case "MOD": {
                V x = toNumber(v.get(0)), y = toNumber(v.get(1));
                if (y.asDouble() == 0) throw new Failure("ZERODIVIDE");
                if (x.kind == 'N' && y.kind == 'N') {
                    BigDecimal r = x.num.remainder(y.num);
                    if (r.signum() != 0 && r.signum() != y.num.signum()) r = r.add(y.num);
                    return V.num(r);
                }
                double p = x.asDouble(), q = y.asDouble();
                return V.flt(p - q * Math.floor(p / q));
            }
            case "MAX": case "MIN": {
                V best = toNumber(v.get(0));
                for (int i = 1; i < v.size(); i++) {
                    V n = toNumber(v.get(i));
                    int cmp = compare(n, best);
                    if (c.name.equals("MAX") ? cmp > 0 : cmp < 0) best = n;
                }
                return best;
            }
            default:
                throw new Failure(c.name + " is not supported in watch expressions");
        }
    }

    private static void need(Call c, List<V> v, int n) {
        if (v.size() < n) throw new Failure(c.name + " needs " + n + " argument" + (n == 1 ? "" : "s"));
    }
}
