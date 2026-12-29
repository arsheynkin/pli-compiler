package pli.compiler;

import pli.compiler.Type.Kind;

/** Result types of PL/I operators, shared by the Resolver and the code generator. */
final class TypeRules {
    private TypeRules() {}

    static final int DEFAULT_FLOAT_DIGITS = 6;

    /** Type an operand is converted to before an arithmetic operation. */
    static Type arithOperand(Type t, int line) {
        switch (t.kind) {
            case BIN:
            case DEC:
            case FLT:
            case CPLX: return t;
            case BOOL:
            case BIT: return Type.BIN31;
            case CHAR: return Type.DECDYN;
            case VOID: throw new CompileError(line, "a procedure without RETURNS has no value");
            default: throw new CompileError(line, "a " + t + " value cannot be used in arithmetic");
        }
    }

    static int fltDigits(Type t) {
        return t.kind == Kind.FLT || (t.kind == Kind.CPLX && !t.cplxFixed()) ? t.prec : 0;
    }

    static int floatPrec(Type a, Type b) {
        int p = Math.max(fltDigits(a), fltDigits(b));
        return p == 0 ? DEFAULT_FLOAT_DIGITS : p;
    }

    static int scaleOf(Type t) {
        return t.kind == Kind.DEC ? t.scale : 0;
    }

    /** Result (and operand) type of + - * / ** ; operands already passed through arithOperand. */
    private static boolean fixedLike(Type t) {
        return t.kind == Kind.BIN || (t.kind == Kind.DEC && t.scale >= 0) || t.cplxFixed();
    }

    /** complex arithmetic: FIXED when both operands are fixed and the operator is + - or *, otherwise FLOAT */
    static Type cplxArith(String op, Type a, Type b) {
        if (fixedLike(a) && fixedLike(b) && (op.equals("+") || op.equals("-") || op.equals("*"))) {
            int qa = a.kind == Kind.BIN ? 0 : a.scale, qb = b.kind == Kind.BIN ? 0 : b.scale;
            return Type.cplx(31, op.equals("*") ? qa + qb : Math.max(qa, qb), true);
        }
        return Type.cplx(floatPrec(a, b), 0, false);
    }

    static Type arith(String op, Type a, Type b) {
        if (a.kind == Kind.CPLX || b.kind == Kind.CPLX) return cplxArith(op, a, b);
        if (op.equals("**")) {
            if (a.kind == Kind.BIN && b.kind == Kind.BIN) return a.u64() ? a : Type.bin(Math.max(a.prec, 31));
            if (a.kind == Kind.DEC && b.kind == Kind.BIN) return Type.DECDYN;
            return Type.flt(floatPrec(a, b));
        }
        if (a.kind == Kind.FLT || b.kind == Kind.FLT) return Type.flt(floatPrec(a, b));
        if (op.equals("/")) return Type.DECDYN;
        if (a.kind == Kind.DEC || b.kind == Kind.DEC) {
            int qa = scaleOf(a), qb = scaleOf(b);
            int q;
            if (qa < 0 || qb < 0) q = -1;
            else if (op.equals("*")) q = qa + qb;
            else q = Math.max(qa, qb);
            return Type.dec(31, q);
        }
        if (a.decimalBase && b.decimalBase) return Type.fixedDec(Math.max(a.prec, b.prec));
        // with an UNSIGNED FIXED BIN(64) operand, its 64 bits: modulo 2**64, read without a sign
        if (a.u64() || b.u64()) return Type.binUnsigned(64);
        return Type.bin(Math.max(Math.max(a.prec, b.prec), 31));
    }

    /** Common type both operands of a comparison are converted to. */
    static Type compare(Type a, Type b, int line) {
        if (a.kind == Kind.VOID || b.kind == Kind.VOID)
            throw new CompileError(line, "a procedure without RETURNS has no value");
        if (a.kind == Kind.JOBJ || b.kind == Kind.JOBJ) {
            if (!(a.kind == Kind.JOBJ || a.isNullPtr()) || !(b.kind == Kind.JOBJ || b.isNullPtr()))
                throw new CompileError(line, "a HANDLE JAVA can be compared only with another HANDLE JAVA, or with NULL()");
            return Type.JOBJECT;
        }
        if (a.kind == Kind.PTR || b.kind == Kind.PTR) {
            if (a.kind != b.kind) throw new CompileError(line, "a POINTER can be compared only with another POINTER");
            return Type.PTR;
        }
        if (a.kind == Kind.LABEL || b.kind == Kind.LABEL) {
            if (a.kind != b.kind) throw new CompileError(line, "a LABEL value can be compared only with another LABEL value");
            return Type.LABEL;
        }
        if (!a.isData() || !b.isData())
            throw new CompileError(line, (a.isData() ? b : a) + " values cannot be compared");
        if (a.kind == Kind.CPLX || b.kind == Kind.CPLX) {
            arithOperand(a, line);
            arithOperand(b, line);
            return Type.cplx(16, 0, false);
        }
        if (a.kind == Kind.BOOL && b.kind == Kind.BOOL) return Type.BOOL;
        if (a.isBitLike() && b.isBitLike()) return Type.bit(Math.max(a.len, b.len));
        if (a.kind == Kind.CHAR && b.kind == Kind.CHAR) return Type.CHARVAR;
        if ((a.kind == Kind.CHAR && b.isBitLike()) || (b.kind == Kind.CHAR && a.isBitLike())) return Type.CHARVAR;
        Type x = arithOperand(a, line), y = arithOperand(b, line);
        if (x.kind == Kind.FLT || y.kind == Kind.FLT) return Type.flt(floatPrec(x, y));
        if (x.kind == Kind.DEC || y.kind == Kind.DEC || x.u64() || y.u64()) return Type.DECDYN;
        return Type.BIN31;
    }
}
