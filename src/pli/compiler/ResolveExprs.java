package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolution of expressions: their types, literals and operators.
 */
abstract class ResolveExprs extends ResolveStorageStmts {
    // ============================================================= expressions

    Type resolveExpr(Expr e, Block b, Ctx ctx, boolean allowArray) {
        Type t = typeExpr(e, b, ctx, allowArray);
        e.type = t;
        return t;
    }

    Type typeExpr(Expr e, Block b, Ctx ctx, boolean allowArray) {
        if (!(e instanceof Ref)) entryCtx = false;
        if (e instanceof NumLit) return literalType(((NumLit) e).text, e.line);
        if (e instanceof StrLit) {
            StrLit s = (StrLit) e;
            return s.bit ? Type.bit(s.value.length())
                    : Type.chr(s.uchar ? s.value.codePointCount(0, s.value.length()) : s.value.length(), false, s.wide ? Type.WIDE : s.uchar ? Type.UCHAR : 0);
        }
        if (e instanceof Temp) return e.type;
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            resolveRef(r, b, ctx, allowArray, false);
            return r.type;
        }
        if (e instanceof Unary) {
            Unary u = (Unary) e;
            Type t = resolveExpr(u.e, b, ctx, false);
            if (u.op.equals("^")) {
                if (t.kind == Kind.BIT) return t;
                if (t.kind == Kind.VOID) throw new CompileError(u.line, "operand has no value");
                if (!t.isData() || t.kind == Kind.CPLX) throw new CompileError(u.line, "'^' cannot be applied to a " + t);
                return Type.BOOL;
            }
            Type a = TypeRules.arithOperand(t, u.line);
            return a.kind == Kind.DEC ? Type.dec(31, a.scale) : a.unpictured();
        }
        if (e instanceof Binary) {
            Binary x = (Binary) e;
            Type l = resolveExpr(x.l, b, ctx, false);
            Type r = resolveExpr(x.r, b, ctx, false);
            switch (x.op) {
                case "+":
                case "-":
                case "*":
                case "/":
                case "**": {
                    if ((l.ord() != null || r.ord() != null) && !x.internal)
                        throw new CompileError(x.line, "ORDINAL values cannot be used in arithmetic (use ORDINALSUCC, ORDINALPRED or BINARYVALUE)");
                    if (l.handleOf() != null || r.handleOf() != null)
                        throw new CompileError(x.line, "HANDLE values cannot be used in arithmetic");
                    if ((x.op.equals("+") || x.op.equals("-")) && (l.kind == Kind.PTR || r.kind == Kind.PTR)) {
                        // pointer arithmetic: p + n, p - n (n bytes), p - q (bytes)
                        if (l.kind == Kind.PTR && r.kind == Kind.PTR) {
                            if (x.op.equals("+")) throw new CompileError(x.line, "two pointers cannot be added");
                            x.operandType = Type.PTR;
                            return Type.bin(63);
                        }
                        if (r.kind == Kind.PTR) {
                            if (x.op.equals("-")) throw new CompileError(x.line, "a pointer cannot be subtracted from a number");
                        }
                        needInteger(l.kind == Kind.PTR ? r : l, x.line, "pointer offset");
                        x.operandType = Type.PTR;
                        return Type.PTR;
                    }
                    Type t = TypeRules.arith(x.op, TypeRules.arithOperand(l, x.line), TypeRules.arithOperand(r, x.line));
                    x.operandType = t;
                    return t;
                }
                case "=":
                case "^=":
                case "<":
                case ">":
                case "<=":
                case ">=":
                    if ((l.ord() != null || r.ord() != null) && l.ord() != r.ord() && !x.internal)
                        throw new CompileError(x.line, "an ORDINAL " + (l.ord() != null ? l.ord().name : r.ord().name)
                                + " can be compared only with another of the same ORDINAL");
                    x.operandType = TypeRules.compare(l, r, x.line);
                    if (x.operandType.kind == Kind.PTR && !x.op.equals("=") && !x.op.equals("^="))
                        throw new CompileError(x.line, "pointers can only be compared with = and ^=");
                    if (x.operandType.kind == Kind.JOBJ && !x.op.equals("=") && !x.op.equals("^="))
                        throw new CompileError(x.line, "HANDLE JAVA values can only be compared with = and ^= (the same object, or not);"
                                + " call compareTo or equals to compare their contents");
                    if (x.operandType.kind == Kind.CPLX && !x.op.equals("=") && !x.op.equals("^="))
                        throw new CompileError(x.line, "complex values can only be compared with = and ^= (compare ABS(z) or REAL(z))");
                    return Type.BOOL;
                case "&":
                case "|":
                case "^":
                    if (l.kind == Kind.VOID || r.kind == Kind.VOID) throw new CompileError(x.line, "operand has no value");
                    if (!l.isData() || !r.isData() || l.kind == Kind.CPLX || r.kind == Kind.CPLX)
                        throw new CompileError(x.line, "'" + x.op + "' cannot be applied to a " + (l.isData() && l.kind != Kind.CPLX ? r : l));
                    if (l.kind == Kind.BIT && r.kind == Kind.BIT) {
                        x.operandType = Type.bit(Math.max(l.len, r.len));
                    } else if (!l.isBitLike() || !r.isBitLike()) {
                        // a number or a character string: each operand becomes a bit string (as BIT(x) gives), and the
                        // operation is on their bits: 3241 & 2048 is '0000100000000000'B
                        x.lBits = bitsOf(l);
                        x.rBits = bitsOf(r);
                        x.operandType = x.lBits.len < 0 || x.rBits.len < 0 ? Type.bit(-1) : Type.bit(Math.max(x.lBits.len, x.rBits.len));
                    } else {
                        x.operandType = Type.BOOL;
                    }
                    return x.operandType;
                case "||":
                    if (l.kind == Kind.VOID || r.kind == Kind.VOID) throw new CompileError(x.line, "operand has no value");
                    // a Java object is concatenated as its toString()
                    if (!(l.isData() || l.kind == Kind.JOBJ) || !(r.isData() || r.kind == Kind.JOBJ))
                        throw new CompileError(x.line, "'||' cannot be applied to a " + (l.isData() || l.kind == Kind.JOBJ ? r : l));
                    if (l.isBitLike() && r.isBitLike()) x.operandType = Type.bit(l.len + r.len);
                    else x.operandType = Type.CHARVAR;
                    return x.operandType;
                default:
                    throw new CompileError(x.line, "internal: unknown operator " + x.op);
            }
        }
        throw new CompileError(e.line, "internal: unknown expression");
    }

    /** the bit string a value of type t becomes, as BIT(x) with no length gives (length -1: as long as needed) */
    static Type bitsOf(Type t) {
        if (t.kind == Kind.BIN) return Type.bit(t.decimalBase ? Math.min(63, (int) Math.ceil(t.prec * 3.32)) : t.prec);
        if (t.kind == Kind.DEC) return Type.bit(Math.min(63, (int) Math.ceil(Math.max(1, t.prec - Math.max(0, t.scale)) * 3.32)));
        if (t.kind == Kind.BOOL) return Type.bit(1);
        if (t.kind == Kind.BIT) return t;
        return Type.bit(-1);
    }

    static Type literalType(String text, int line) {
        int hash = text.indexOf('#');
        if (hash >= 0) {
            // 1011B, 'FF'XN: value#S<precision>; 'FF'XU: value#U<precision>; 10.1B: value#B<p>,<q>
            if (text.charAt(hash + 1) == 'B') {
                String[] pq = text.substring(hash + 2).split(",");
                return Type.binScaled(Integer.parseInt(pq[0]), Integer.parseInt(pq[1]));
            }
            int p = Integer.parseInt(text.substring(hash + 2));
            return text.charAt(hash + 1) == 'U' ? Type.binUnsigned(p) : Type.bin(Math.max(1, p));
        }
        if (text.endsWith("I")) return Type.cplxOf(literalType(text.substring(0, text.length() - 1), line));
        if (text.contains("E")) {
            String mant = text.substring(0, text.indexOf('E')).replace(".", "");
            String digits = mant.replaceFirst("^0+(?=\\d)", "");
            return Type.flt(Math.max(1, Math.min(17, digits.length())));
        }
        int dot = text.indexOf('.');
        if (dot >= 0) {
            int q = text.length() - dot - 1;
            int p = text.length() - 1;
            if (q == 0) return Type.fixedDec(Math.max(1, p));
            if (p > 31) throw new CompileError(line, "decimal constant has too many digits");
            return Type.dec(Math.max(p, 1), q);
        }
        if (text.length() > 18) {
            if (text.length() > 31) throw new CompileError(line, "constant " + text + " is too large");
            return Type.dec(text.length(), 0);
        }
        return Type.fixedDec(text.length());
    }

    /** the variable a reference names, before any rewriting (null if it names none) */
    /** A = XA, BY DIMACROSS(J): the DIMACROSS structures among the operands are subscripted with (J) */
    void byDimacross(AssignStmt as, Block b) {
        int n = 0;
        List<Expr> ops = new ArrayList<>(as.targets);
        ops.add(as.value);
        for (Expr e : ops) {
            if (!(e instanceof Ref)) continue;
            Ref r = (Ref) e;
            Var v = lookupVar(r, b);
            if (v == null || !(v.dimacross || v.root != null && v.root.dimacross)) continue;
            if (r.args != null) throw new CompileError(as.line, "with BY DIMACROSS, " + r.fullName() + " takes no subscripts: the DIMACROSS index is its subscript");
            r.args = new ArrayList<>(List.of(copyExpr(as.byDimacross)));
            n++;
        }
        if (n == 0) throw new CompileError(as.line, "BY DIMACROSS: neither side is a DIMACROSS structure");
    }

    /** a reference to an OFFSET declared with LOCATES: resolved; the hidden variable of its LOCATES */
    Var locatesOf(Expr x, Block b, Ctx ctx, String fn, int line) {
        if (!(x instanceof Ref)) throw new CompileError(line, fn + " needs an OFFSET declared with LOCATES");
        Ref probe = (Ref) copyExpr(x);
        resolveExpr(probe, b, ctx, false);
        Var v = probe.var;
        if (v == null || v.locatesName == null || probe.kind == RefKind.ARRAY)
            throw new CompileError(line, fn + " needs one OFFSET declared with LOCATES (not " + ((Ref) x).fullName() + ")");
        return v;
    }

    /** LOCVAL(x [, a]): x -> the hidden BASED variable of x's LOCATES attributes */
    void locval(Ref r, Block b, Ctx ctx) {
        if (r.args == null || r.args.isEmpty() || r.args.size() > 2) throw new CompileError(r.line, "LOCVAL takes an OFFSET and an optional AREA");
        Expr x = r.args.get(0);
        Var v = locatesOf(x, b, ctx, "LOCVAL", r.line);
        if (r.args.size() > 1) {
            Type at = resolveExpr(r.args.get(1), b, ctx, false);
            if (at.kind != Kind.AREA) throw new CompileError(r.line, "the second argument of LOCVAL must be an AREA");
        }
        r.names.clear();
        r.names.add(v.locatesName);
        r.args = null;
        r.qualifier = x;
        r.defaultQual = false;
    }

    /** CALL LOCNEWSPACE(x [, a]): ALLOCATE hidden IN(a) SET(x); CALL LOCNEWVALUE(v, x [, a]): that, then LOCVAL(x) = v */
    void locNew(CallStmt c, Block b, Ctx ctx) {
        Ref t = c.target;
        String fn = t.names.get(0);
        boolean value = fn.equals("LOCNEWVALUE");
        List<Expr> a = t.args == null ? List.of() : t.args;
        int first = value ? 1 : 0;
        if (a.size() < first + 1 || a.size() > first + 2)
            throw new CompileError(c.line, fn + (value ? " takes a value, an OFFSET and an optional AREA" : " takes an OFFSET and an optional AREA"));
        Expr x = a.get(first);
        Var v = locatesOf(x, b, ctx, fn, c.line);
        Expr area = a.size() > first + 1 ? a.get(first + 1) : v.offsetArea != null ? copyExpr(v.offsetArea) : null;
        if (area == null)
            throw new CompileError(c.line, fn + ": give the AREA, since " + v.qual + " is declared OFFSET without one");
        AllocateStmt al = new AllocateStmt();
        al.line = c.line;
        AllocItem it = new AllocItem();
        it.line = c.line;
        it.target = new Ref(new ArrayList<>(List.of(v.locatesName)), null);
        it.target.line = c.line;
        it.in = area;
        if (!(x instanceof Ref)) throw new CompileError(c.line, fn + " needs an OFFSET variable");
        it.set = (Ref) copyExpr(x);
        al.items.add(it);
        c.replacement = new ArrayList<>(List.of(al));
        if (value) {
            Ref lv = new Ref(new ArrayList<>(List.of("LOCVAL")), new ArrayList<>(List.of(copyExpr(x))));
            lv.line = c.line;
            AssignStmt as = new AssignStmt(new ArrayList<>(List.of(lv)), a.get(0));
            as.line = c.line;
            c.replacement.add(as);
        }
        resolveStmts(c.replacement, b, ctx);
    }

    Var lookupVar(Ref r, Block b) {
        Object o = lookup(r, b);
        return o instanceof Var ? (Var) o : null;
    }
}
