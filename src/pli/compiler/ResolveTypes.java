package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Declarations, continued: UNION layouts, overlays, GENERIC, ENTRY declarations and the
 * type given by attributes.
 */
abstract class ResolveTypes extends ResolveDeclItems {
    /** bits and alignment (in bits) of an item of a UNION's layout */
    long[] layout(DeclItem it, Block b, int inherited, java.util.IdentityHashMap<DeclItem, Long> offsets, long at) {
        Attrs a = it.attrs;
        int align = a.align != 0 ? a.align : inherited;
        long count = 1;
        if (it.dims != null) {
            for (Bound bd : it.dims) {
                Long lo = bd.lo == null ? Long.valueOf(1) : constValue(bd.lo), hi = bd.hi == null ? null : constValue(bd.hi);
                if (bd.star || lo == null || hi == null)
                    throw new CompileError(it.line, "an array in a UNION needs constant bounds (" + it.name + ")");
                count *= Math.max(hi - lo + 1, 0);
            }
        }
        long size, al;
        if (it.members.isEmpty()) {
            Attrs ea = withDefaults(a, it.name, b);
            Type t = typeOf(ea, it.name, it.line);
            if (t.kind == Kind.CHAR && t.len < 0 || t.kind == Kind.BIT && t.len < 0)
                throw new CompileError(it.line, "a string in a UNION needs a constant length (" + it.name + ")");
            int bits = Builtins.unspecBits(t);
            if (bits < 0 || ea.init != null && false)
                throw new CompileError(it.line, it.name + " is " + Type.an(t) + ", which cannot be a member of a UNION");
            size = bits;
            boolean unal = align == 2 || (align == 0 && (t.isString() || t.numericPic()));
            if (t.kind == Kind.BIT || t.kind == Kind.BOOL) al = unal ? 1 : 8;
            else if (unal) al = 8;
            else if (t.kind == Kind.CHAR && t.varying) al = 16;
            else if (t.kind == Kind.BIN && !t.decimalBase || t.kind == Kind.FLT || t.kind == Kind.PTR || t.kind == Kind.CPLX)
                al = Math.min(size, 64);
            else al = 8;
            if (a.init != null) throw new CompileError(it.line, "a member of a UNION cannot have INITIAL (" + it.name + ")");
            offsets.put(it, at);
        } else {
            boolean union = a.union;
            long off = 0, max = 0;
            al = 1;
            offsets.put(it, at);
            for (DeclItem m : it.members) {
                long[] probe = layout(m, b, align, new java.util.IdentityHashMap<>(), 0);
                long mal = probe[1];
                long start = union ? 0 : roundUp(off, mal);
                long[] got = layout(m, b, align, offsets, at + start);
                al = Math.max(al, mal);
                if (union) max = Math.max(max, got[0]);
                else off = start + got[0];
            }
            size = roundUp(union ? max : off, al);
        }
        long elem = roundUp(size, al);
        return new long[] {it.dims == null ? size : elem * count, al, elem};
    }

    static long roundUp(long v, long a) { return a <= 1 ? v : (v + a - 1) / a * a; }

    /**
     * UNION u: its storage is a hidden BIT string (one element of it for each element of u);
     * each member is an overlay: its value is the bits at its offset, converted (see UNSPEC).
     */
    void declareUnion(DeclItem it, Var sv, Block b, Ctx ctx, String qual, Var root, List<Bound> dims, boolean top) {
        java.util.IdentityHashMap<DeclItem, Long> offsets = new java.util.IdentityHashMap<>();
        long[] lay = layout(it, b, it.attrs.align, offsets, 0);
        long bits = it.dims == null ? lay[0] : lay[2];
        if (bits > 32767 * 8) throw new CompileError(it.line, "UNION " + qual + " is too large");
        DeclItem h = new DeclItem();
        h.level = it.level + 1;
        h.name = "PLI$U" + (nextUnion++);
        h.line = it.line;
        h.attrs = new Attrs();
        h.attrs.isBit = true;
        h.attrs.strLen = (int) bits;
        h.attrs.line = it.line;
        int before = root.leaves.size();
        declareItem(h, b, ctx, qual, root, dims);
        Var hid = root.leaves.get(root.leaves.size() - 1);
        if (!top) sv.leaves.addAll(root.leaves.subList(before, root.leaves.size()));
        else sv.leaves = root.leaves;
        int hdims = dims == null ? 0 : dims.size();
        for (DeclItem m : it.members) declareOverlay(m, b, ctx, qual, root, dims, hid, hdims, offsets, null);
    }

    void declareOverlay(DeclItem it, Block b, Ctx ctx, String prefix, Var root, List<Bound> outer, Var hid, int hdims,
            java.util.IdentityHashMap<DeclItem, Long> offsets, Var parent) {
        List<Bound> dims = outer;
        if (it.dims != null) {
            dims = outer == null ? new ArrayList<>() : new ArrayList<>(outer);
            dims.addAll(it.dims);
        }
        String qual = prefix + "." + it.name;
        Attrs a = it.attrs;
        if (a.based || a.controlled || a.isStatic || a.external || a.defined != null || a.like != null)
            throw new CompileError(it.line, "a member of a UNION (" + qual + ") cannot have storage attributes, DEFINED or LIKE");
        List<Var> same = b.byName.get(it.name);
        if (same != null) for (Var v : same)
            if (v.qual.equals(qual)) throw new CompileError(it.line, qual + " is declared twice in the same block");
        Var v = new Var();
        v.name = it.name;
        v.qual = qual;
        jsonAttrs(v, it);
        v.owner = ctx;
        v.line = it.line;
        v.declBlock = b;
        v.dims = dims;
        v.root = root;
        v.based = root.based;
        v.unionBits = hid;
        v.unionOff = offsets.get(it);
        v.id = nextId++;
        if (!it.members.isEmpty()) {
            v.structure = true;
            v.type = Type.VOID;
            v.leaves = new ArrayList<>();
            v.decl = it;
            b.byName.computeIfAbsent(v.name, k -> new ArrayList<>()).add(v);
            for (DeclItem m : it.members) declareOverlay(m, b, ctx, qual, root, dims, hid, hdims, offsets, v);
        } else {
            a = withDefaults(a, it.name, b);
            v.type = typeOf(a, it.name, it.line);
            v.unionSize = Builtins.unspecBits(v.type);
            if (it.dims != null) {
                long[] lay = layout(it, b, a.align, new java.util.IdentityHashMap<>(), 0);
                v.unionSize = (int) lay[2];
            }
            v.javaName = sanitize(qual) + "$" + v.id;
            b.add(v);
        }
        for (Var x = parent; x != null; x = null) x.leaves.add(v);
        if (parent != null && v.structure) parent.leaves.addAll(v.leaves);
        if (parent != null && v.structure) parent.leaves.remove(v);
    }

    /** a reference to member v of a UNION: the bits of the union that hold it, as a value of v's type */
    void rewriteUnion(Ref r, Var v, Block b, Ctx ctx) {
        Var hid = v.unionBits;
        int hd = hid.dims == null ? 0 : hid.dims.size();
        int vd = v.dims == null ? 0 : v.dims.size();
        int line = r.line;
        int given = r.args == null ? 0 : r.args.size();
        if (given != vd) {
            if (vd > 0 && given == 0)
                throw new CompileError(line, v.qual + " is an array in a UNION: use it element by element (" + v.qual + "(i))");
            throw new CompileError(line, v.qual + " has " + n(vd, "dimension") + ", but " + given(given, "subscript"));
        }
        List<Expr> hsubs = new ArrayList<>();
        for (int k = 0; k < hd; k++) hsubs.add(copyExpr(r.args.get(k)));
        Ref h = new Ref(new ArrayList<>(java.util.Arrays.asList(hid.qual.split("\\."))), hsubs.isEmpty() ? null : hsubs);
        h.line = line;
        if (r.qualifier != null && !r.defaultQual) h.qualifier = copyExpr(r.qualifier);
        Expr start = num(v.unionOff + 1, line);
        int bits = Builtins.unspecBits(v.type);
        if (vd > hd) {
            // the element of v's own dimensions, in row-major order
            Expr off = null;
            for (int k = hd; k < vd; k++) {
                Bound bd = v.dims.get(k);
                Expr lo = bd.lo != null ? copyExpr(bd.lo) : num(1, line);
                Expr idx = bin("-", copyExpr(r.args.get(k)), lo);
                if (off != null) {
                    Expr ext = bin("+", bin("-", copyExpr(bd.hi), bd.lo != null ? copyExpr(bd.lo) : num(1, line)), num(1, line));
                    off = bin("+", bin("*", off, ext), idx);
                } else {
                    off = idx;
                }
            }
            long elem = v.unionSize;
            start = bin("+", start, bin("*", off, num(elem, line)));
        }
        Ref sub = new Ref(new ArrayList<>(List.of("SUBSTR")), new ArrayList<>(List.of(h, start, num(bits, line))));
        sub.line = line;
        resolveRef(sub, b, ctx, false, false);
        r.names.clear();
        r.names.add("PLI$UNION");
        r.args = new ArrayList<>(List.of(sub));
        r.qualifier = null;
        r.defaultQual = false;
        r.kind = RefKind.BUILTIN;
        r.builtin = "PLI$UNION";
        r.type = v.type;
        r.var = null;
    }

    static boolean isGeneric(String name, Block b) {
        for (Block x = b; x != null; x = x.parent) if (x.generics.containsKey(name)) return true;
        return false;
    }

    /** does an argument of type t (an array if arr) match GENERIC descriptor d? */
    boolean genericMatch(ParamDesc d, Type t, boolean arr, int dimsGiven, Block b) {
        if (d.any) return true;
        boolean darr = d.dims != null;
        if (darr != arr) return false;
        if (darr && d.dims.size() != dimsGiven) return false;
        Attrs a = d.attrs.copy();
        if (a.typeName != null || a.ordType != null) expandTypeAttrs(a, b, d.line);
        if (a.ordinal != null) return t.ord() == a.ordinal;
        if (t.ord() != null) return false;
        if (a.handleType != null) return a.handleType.equals(t.handleOf());
        if (a.isPtr) return t.kind == Kind.PTR;
        if (a.isFile) return t.kind == Kind.FILE;
        if (a.entry) return t.kind == Kind.ENTRY;
        if (a.isEvent) return t.kind == Kind.EVENT;
        if (a.isTask) return t.kind == Kind.TASK;
        if (a.isArea) return t.kind == Kind.AREA;
        if (a.isChar) return t.kind == Kind.CHAR && (t.flags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR)) == (a.strFlags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR))
                && (!a.varying || t.varying);
        if (a.isBit) return t.kind == Kind.BIT || t.kind == Kind.BOOL;
        if (a.pic != null) return t.pic != null;
        if (a.complex) return t.kind == Kind.CPLX;
        if (a.scale == null && a.base == null && a.prec == null) return false;
        if (!t.isNumeric() || t.kind == Kind.CPLX) return false;
        boolean flt = t.kind == Kind.FLT;
        boolean dec = t.kind == Kind.DEC || t.decimalBase || t.pic != null;
        if (a.scale != null && a.scale.equals("FLOAT") != flt) return false;
        if (a.scale == null && !flt && a.base != null) { /* FIXED is the default only with a base: BIN means FIXED BIN */ }
        if (a.scale == null && flt) return false;
        if (a.base != null && a.base.equals("DECIMAL") != dec) return false;
        if (a.base == null && !dec && a.scale != null && !flt) return false; // FIXED alone means FIXED DECIMAL
        if (a.prec != null && a.prec != t.prec) return false;
        return true;
    }

    /** the alternative of a GENERIC chosen by the arguments of reference r */
    String chooseGeneric(String name, List<GenericAlt> alts, Ref r, Block b, Ctx ctx) {
        List<Type> types = new ArrayList<>();
        List<Boolean> arrs = new ArrayList<>();
        List<Integer> dims = new ArrayList<>();
        if (r.args != null) {
            for (Expr a : r.args) {
                Expr c = copyExpr(a);
                Type t = resolveExpr(c, b, ctx, true);
                boolean arr = c instanceof Ref && ((Ref) c).kind == RefKind.ARRAY;
                types.add(t);
                arrs.add(arr);
                dims.add(arr ? ((Ref) c).var.dims.size() : 0);
            }
        }
        String otherwise = null;
        for (GenericAlt g : alts) {
            if (g.otherwise) {
                otherwise = g.entry;
                continue;
            }
            if (g.descs.size() != types.size()) continue;
            boolean ok = true;
            for (int i = 0; i < types.size() && ok; i++) ok = genericMatch(g.descs.get(i), types.get(i), arrs.get(i), dims.get(i), b);
            if (ok) return g.entry;
        }
        if (otherwise != null) return otherwise;
        StringBuilder sb = new StringBuilder();
        for (Type t : types) sb.append(sb.length() == 0 ? "" : ", ").append(t);
        throw new CompileError(r.line, "no alternative of GENERIC " + name + " matches the arguments (" + sb + ")");
    }

    /** the parameters of a procedure and of its ENTRY statements */
    Set<String> paramNames(Proc p) {
        Set<String> n = paramNameSets.get(p);
        if (n != null) return n;
        return new HashSet<>(p.node.params);
    }

    /** a self-defining member: CHAR(e REFER(n)) or (e REFER(n)) bounds */
    void declareRefer(Var v, Attrs a, DeclItem it, String qual) {
        if (v.root == v || !v.root.based)
            throw new CompileError(it.line, "REFER can be used only in a member of a BASED structure (" + qual + ")");
        if (a.strLenRefer != null) {
            if (a.varying) throw new CompileError(it.line, "a VARYING string cannot have a REFER length");
            v.lenExpr = a.strLenExpr;
            v.lenRefer = referMember(v, a.strLenRefer, it.line);
        }
        if (it.dims != null) {
            v.boundRefers = new ArrayList<>();
            int outer = v.dims.size() - it.dims.size();
            for (int k = 0; k < outer; k++) v.boundRefers.add(null);
            for (Bound bd : it.dims) v.boundRefers.add(bd.refer == null ? null : referMember(v, bd.refer, it.line));
        }
    }

    /** the member named in REFER(name): an earlier scalar FIXED member of the same structure */
    Var referMember(Var v, Ref name, int line) {
        Var found = null;
        for (Var m : v.root.leaves)
            if (m.qual.equals(name.fullName()) || qualMatches(m.qual, name.names)) found = m;
        if (found == null)
            throw new CompileError(line, "REFER(" + name.fullName() + "): it must name an earlier member of structure " + v.root.qual);
        if (found.isArray() || found.type.kind != Kind.BIN)
            throw new CompileError(line, "REFER(" + name.fullName() + "): " + found.qual + " must be a scalar FIXED BINARY (or FIXED"
                    + " DECIMAL without a fraction) member");
        return found;
    }

    Var implicitVar(String name, Block b, Ctx owner, int line) {
        Var v = new Var();
        v.name = name;
        v.qual = name;
        Attrs d = withDefaults(new Attrs(), name, b);
        v.type = typeless(d) ? defaultType(name) : typeOf(d, name, line);
        v.owner = owner;
        v.id = nextId++;
        v.line = line;
        v.implicit = true;
        v.root = v;
        v.leaves = new ArrayList<>(List.of(v));
        v.declBlock = b;
        v.isField = owner instanceof Proc && ((Proc) owner).isMain;
        v.javaName = sanitize(name) + "$" + v.id;
        b.add(v);
        allVars.add(v);
        return v;
    }

    /** The parameters and RETURNS of an ENTRY declaration. */
    Proc entrySig(Attrs a, String name, int line) {
        Proc e = new Proc();
        e.name = name;
        e.declLine = line;
        e.checked = a.entryParams != null;
        e.byValue = a.byValueOpt;
        if (a.entryParams != null) {
            int i = 0;
            for (ParamDesc d : a.entryParams) {
                Var pv = new Var();
                pv.name = pv.qual = name + "#" + (++i);
                if (d.any) {
                    // no descriptor: each call passes the argument as it is (its type is the argument's)
                    pv.noDesc = true;
                    pv.type = Type.PTR;
                    pv.param = true;
                    pv.line = d.line;
                    pv.root = pv;
                    pv.leaves = new ArrayList<>(List.of(pv));
                    e.params.add(pv);
                    continue;
                }
                if (d.struct != null) {
                    pv.type = Type.PTR;
                    pv.structLeaves = new ArrayList<>();
                    descLeaves(d.struct, pv.structLeaves, 0);
                    pv.optional = d.struct.attrs.optional;
                    pv.param = true;
                    pv.line = d.line;
                    pv.root = pv;
                    pv.leaves = new ArrayList<>(List.of(pv));
                    e.params.add(pv);
                    continue;
                }
                Attrs da = d.attrs;
                if (!da.isFile && !da.fileAttrs.isEmpty()) da.isFile = true;
                pv.type = typeOf(da, null, d.line);
                pv.optional = da.optional;
                pv.list = da.list;
                if (da.entry) pv.sig = entrySig(da, name + " parameter " + i, d.line);
                pv.dims = d.dims;
                if (d.dims != null) for (Bound bd : d.dims) if (!bd.star)
                    throw new CompileError(d.line, "give array parameter descriptors with (*) bounds, e.g. ENTRY((*) FIXED BIN)");
                pv.param = true;
                pv.line = d.line;
                pv.root = pv;
                pv.leaves = new ArrayList<>(List.of(pv));
                e.params.add(pv);
            }
        }
        if (a.returns != null) {
            e.ret = typeOf(a.returns, null, line);
            if (e.ret.kind == Kind.AREA || e.ret.kind == Kind.EVENT || e.ret.kind == Kind.TASK)
                throw new CompileError(line, "RETURNS(" + e.ret + ") is not supported");
        }
        return e;
    }

    /** DECLARE name ENTRY [(descriptors)] [RETURNS(...)] [EXTERNAL[('name')]]: an external procedure. */
    void declareEntry(DeclItem it, Block b) {
        Attrs a = it.attrs;
        if (a.any() || a.init != null || a.controlled || a.based || a.isStatic)
            throw new CompileError(it.line, "ENTRY " + it.name + " cannot have data attributes (put them in RETURNS(...))");
        Proc e = entrySig(a, it.name, it.line);
        e.external = true;
        if (a.javaOpt) {
            // OPTIONS(JAVA) EXTERNAL('pkg.Class.method'): a public static method of a Java class
            if (a.extNameRaw == null)
                throw new CompileError(it.line, "OPTIONS(JAVA) entry " + it.name + " needs EXTERNAL('package.Class.method'),"
                        + " e.g. EXTERNAL('java.lang.Math.sqrt')");
            String[] cm = JavaLink.split(a.extNameRaw, it.name, it.line);
            e.javaClass = cm[0];
            e.javaMethod = cm[1];
            JavaLink.findClass(e.javaClass, it.name, it.line); // reported at the declaration if it is missing
            if (e.params != null) for (Var pv : e.params)
                if (pv.structLeaves != null)
                    throw new CompileError(it.line, "OPTIONS(JAVA) entry " + it.name + ": a Java method cannot take structures");
        }
        String ext = a.extName != null ? a.extName : it.name;
        e.extClass = sanitize(ext);
        e.method = sanitize(ext);
        Proc prev = b.procs.get(it.name);
        if (prev != null) {
            if (prev.external) throw new CompileError(it.line, it.name + " is declared twice in the same block");
            return; // the ENTRY declaration of an internal procedure of this block: the procedure itself is used
        }
        b.procs.put(it.name, e);
    }

    /** A file constant declared by its use in FILE(name), in the outermost block of the procedure. */
    Var implicitFile(String name, Ctx ctx, int line) {
        Proc top = topProc(ctx);
        Var v = new Var();
        v.name = v.qual = name;
        v.type = Type.FILE;
        v.owner = top;
        v.id = nextId++;
        v.line = line;
        v.root = v;
        v.leaves = new ArrayList<>(List.of(v));
        v.declBlock = top.block;
        v.fileConst = true;
        v.isStatic = true;
        v.isField = true;
        v.external = true;
        v.fileAttrs = "";
        v.javaName = sanitize(name) + "$" + v.id;
        top.block.add(v);
        allVars.add(v);
        if (!name.equals("SYSIN") && !name.equals("SYSPRINT"))
            warnings.add("line " + line + ": " + name + " is not declared; it is taken to be a FILE (EXTERNAL)");
        return v;
    }

    /** Resolve a file reference: FILE(f), ENDFILE(f), LINENO(f), ... */
    Type resolveFile(Expr e, Block b, Ctx ctx, String what) {
        if (e instanceof Ref) {
            Ref r = (Ref) e;
            if (r.names.size() == 1 && r.args == null && r.qualifier == null && lookup(r, b) == null)
                implicitFile(r.names.get(0), ctx, r.line);
        }
        Type t = resolveExpr(e, b, ctx, false);
        if (t.kind != Kind.FILE) throw new CompileError(e.line, what + ": " + (e instanceof Ref ? ((Ref) e).fullName() + " is not a file"
                : "expected a file"));
        return t;
    }

    /** PL/I implicit typing: names starting with I-N are FIXED BIN(15), others FLOAT DEC(6). */
    static Type defaultType(String name) {
        char c = name.charAt(0);
        return (c >= 'I' && c <= 'N') ? Type.BIN15 : Type.FLT6;
    }

    Type typeOf(Attrs a, String name, int line) {
        if (a.complex) {
            if (a.pic != null || a.isChar || a.isBit || a.isPtr || a.isEvent || a.isTask || a.isArea || a.isFile || a.entry)
                throw new CompileError(line, "COMPLEX applies only to FIXED or FLOAT arithmetic data"
                        + (name != null ? " (" + name + ")" : ""));
            a.complex = false;
            try {
                Type real = typeOf(a, name, line);
                return Type.cplxOf(real);
            } finally {
                a.complex = true;
            }
        }
        int special = (a.isPtr ? 1 : 0) + (a.isEvent ? 1 : 0) + (a.isTask ? 1 : 0) + (a.isArea ? 1 : 0)
                + (a.isFile ? 1 : 0) + (a.entry ? 1 : 0) + (a.isLabel ? 1 : 0);
        if (a.ordinal != null || a.ordType != null) {
            if (a.ordinal == null) throw new CompileError(line, "ORDINAL " + a.ordType + " is not defined");
            if (special > 0 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.pic != null)
                throw new CompileError(line, "ORDINAL gives the whole type" + (name != null ? " of " + name : ""));
            return Type.ordinal(a.ordinal);
        }
        if (a.handleType != null && special == 1 && a.scale == null && a.base == null && !a.isChar && !a.isBit)
            return Type.handle(a.handleType);
        if (a.javaType != null) {
            if (special > 0 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.varying
                    || a.pic != null || a.complex)
                throw new CompileError(line, "HANDLE JAVA gives the whole type" + (name != null ? " of " + name : ""));
            return Type.jobj(JavaLink.handleClass(a.javaType, line));
        }
        if (a.pic != null) {
            if (special > 0 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.varying)
                throw new CompileError(line, "PICTURE gives the whole type" + (name != null ? " of " + name : "")
                        + "; it cannot be combined with FIXED, FLOAT, BINARY, DECIMAL, CHARACTER, BIT or VARYING");
            return Type.picture(pli.runtime.Pic.of(a.pic));
        }
        if (special > 0) {
            if (special > 1 || a.scale != null || a.base != null || a.prec != null || a.isChar || a.isBit || a.varying)
                throw new CompileError(line, "conflicting attributes" + (name != null ? " for " + name : ""));
            if (a.isFile) return Type.FILE;
            if (a.entry) return Type.ENTRY;
            if (a.isLabel) return Type.LABEL;
            if (a.isPtr) return Type.PTR;
            if (a.isEvent) return Type.EVENT;
            if (a.isTask) return Type.TASK;
            return Type.area(a.areaSize);
        }
        if (a.isChar) return Type.chr(a.starLen ? -1 : a.strLen, a.varying, a.strFlags);
        if (a.isBit) {
            if (a.varying) return Type.bitVar(a.starLen ? -1 : a.strLen);
            return Type.bit(a.starLen ? -1 : a.strLen);
        }
        if (a.varying) throw new CompileError(line, "VARYING needs CHARACTER");
        if (a.scale == null && a.base == null) {
            if (a.prec != null) throw new CompileError(line, "precision given without FIXED/FLOAT/BINARY/DECIMAL");
            return name == null ? Type.FLT6 : defaultType(name);
        }
        // a scale factor means FIXED: DEC(12,2) is FIXED DEC(12,2) (otherwise FLOAT is the default)
        String scale = a.scale != null ? a.scale : a.frac != null ? "FIXED" : "FLOAT";
        String base = a.base != null ? a.base : "DECIMAL";
        if (scale.equals("FIXED")) {
            if (base.equals("BINARY")) {
                int p = a.prec != null ? a.prec : 15;
                if (p < 1 || p > (a.unsigned && (a.frac == null || a.frac == 0) ? 64 : 63))
                    throw new CompileError(line, a.unsigned ? "UNSIGNED FIXED BINARY precision must be 1..64" : "FIXED BINARY precision must be 1..63");
                if (a.frac != null && a.frac != 0) {
                    if (a.frac < -128 || a.frac > 127) throw new CompileError(line, "FIXED BINARY scale factor must be -128..127");
                    if (a.frac > 0 && a.frac > 60) throw new CompileError(line, "FIXED BINARY scale factor is too large (at most 60)");
                    return Type.binScaled(p, a.frac);
                }
                if (a.unsigned) {
                    return Type.binUnsigned(p);
                }
                return Type.bin(p);
            }
            int p = a.prec != null ? a.prec : 5;
            int q = a.frac != null ? a.frac : 0;
            if (p < 1 || p > 31) throw new CompileError(line, "FIXED DECIMAL precision must be 1..31");
            if (q < 0 || q > p) throw new CompileError(line, "FIXED DECIMAL scale must be 0..precision");
            if (q == 0 && p <= 18) return Type.fixedDec(p);
            return Type.dec(p, q);
        }
        if (a.frac != null) throw new CompileError(line, "FLOAT cannot have a scale factor");
        if (base.equals("BINARY")) {
            int p = a.prec != null ? a.prec : 21;
            int digits = Math.max(1, Math.min(17, (int) Math.ceil(p * 0.30103)));
            return p <= 21 ? Type.fltShort(digits) : Type.flt(digits);
        }
        int p = a.prec != null ? a.prec : 6;
        return Type.flt(Math.max(1, Math.min(17, p)));
    }
}
