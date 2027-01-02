package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;

/**
 * Declarations, continued: DEFAULT rules, and the declaration of each item.
 */
abstract class ResolveDeclItems extends ResolveDecls {
    // ------------------------------------------------------------------ DEFAULT

    static boolean inRange(DefaultRule r, String name) {
        for (DefaultRange g : r.ranges) {
            if (g.all) return true;
            if (g.prefix != null && name.startsWith(g.prefix)) return true;
            if (g.from != null) {
                char c = name.charAt(0);
                if (c >= g.from.charAt(0) && c <= g.to.charAt(0)) return true;
            }
        }
        return false;
    }

    static boolean typeless(Attrs a) {
        return !a.any() && !a.entry && !a.isLabel && a.generic == null && a.handleType == null;
    }

    /** complete a with the attributes of a DEFAULT rule r: only those a lacks and that fit with those it has */
    static void fill(Attrs a, Attrs r) {
        if (typeless(a)) {
            a.scale = r.scale;
            a.base = r.base;
            a.prec = r.prec;
            a.frac = r.frac;
            a.isChar = r.isChar;
            a.isBit = r.isBit;
            a.strLen = r.strLen;
            a.noLen = r.noLen;
            a.starLen = r.starLen;
            a.varying |= r.varying;
            a.strFlags |= r.strFlags;
            a.complex = r.complex;
            a.isPtr = r.isPtr;
            a.isEvent = r.isEvent;
            a.isTask = r.isTask;
            a.isArea = r.isArea;
            a.areaSize = r.areaSize;
            a.pic = r.pic;
            a.ordType = r.ordType;
            a.ordinal = r.ordinal;
            a.handleType = r.handleType;
            if (r.isFile) a.isFile = true;
        } else if (!a.isChar && !a.isBit && a.pic == null && !a.isPtr && (a.scale != null || a.base != null)) {
            if (a.scale == null && a.frac != null) a.scale = "FIXED"; // DEC(7,2): a scale factor means FIXED, before defaults
            boolean arith = r.scale != null || r.base != null;
            if (arith && a.scale == null && (a.base == null || r.base == null || r.base.equals(a.base))) a.scale = r.scale;
            if (arith && a.base == null && (r.scale == null || r.scale.equals(a.scale))) a.base = r.base;
            if (a.prec == null && r.prec != null && java.util.Objects.equals(a.scale, r.scale != null ? r.scale : a.scale)
                    && java.util.Objects.equals(a.base, r.base != null ? r.base : a.base)) {
                a.prec = r.prec;
                a.frac = r.frac;
            }
            a.complex |= r.complex;
        }
        if (!a.isStatic && !a.controlled && !a.based) {
            a.isStatic = r.isStatic;
            a.controlled = r.controlled;
        }
        if (a.init == null) a.init = r.init;
        if (a.align == 0) a.align = r.align;
    }

    /** VALUE(...) of a DEFAULT rule: precisions and lengths for attributes given without them */
    static void fillValue(Attrs a, Attrs v) {
        if ((a.isChar && v.isChar || a.isBit && v.isBit) && a.noLen && !a.starLen && v.strLen != null && !v.noLen) {
            if (a.isChar != v.isChar || (a.strFlags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR)) != (v.strFlags & (Type.WIDE | Type.GRAPHIC | Type.UCHAR))) return;
            a.strLen = v.strLen;
            a.noLen = false;
            return;
        }
        if (a.prec != null || a.isChar || a.isBit || a.pic != null || v.prec == null) return;
        if (a.scale == null && a.base == null) return;
        String sa = a.scale != null ? a.scale : "FLOAT", ba = a.base != null ? a.base : "DECIMAL";
        String sv = v.scale != null ? v.scale : sa, bv = v.base != null ? v.base : ba;
        if (sa.equals(sv) && ba.equals(bv)) {
            a.prec = v.prec;
            a.frac = v.frac;
        }
    }

    /** a's attributes with the DEFAULT rules in force in block b for name applied (a itself if none applies) */
    Attrs withDefaults(Attrs a, String name, Block b) {
        Attrs out = a;
        for (Block x = b; x != null; x = x.parent) {
            for (DefaultRule r : x.defaults) {
                if (r.descriptors || !inRange(r, name)) continue;
                if (out == a) out = a.copy();
                if (r.attrs.ordType != null && r.attrs.ordinal == null) expandTypeAttrs(r.attrs, x, r.line);
                if (r.attrs.typeName != null) expandTypeAttrs(r.attrs, x, r.line);
                fill(out, r.attrs);
                for (Attrs v : r.values) fillValue(out, v);
            }
        }
        return out;
    }

    /** DEFAULT DESCRIPTORS rules: complete the attributes of a parameter descriptor */
    Attrs descriptorDefaults(Attrs a, Block b) {
        Attrs out = a;
        for (Block x = b; x != null; x = x.parent) {
            for (DefaultRule r : x.defaults) {
                if (!r.descriptors) continue;
                if (out == a) out = a.copy();
                fill(out, r.attrs);
                for (Attrs v : r.values) fillValue(out, v);
            }
        }
        return out;
    }

    void declareStmt(Stmt s, Block b, Ctx ctx) {
        if (s == null) return;
        if (!(s instanceof ProcStmt)) for (String l : s.labels) addLabel(ctx, l, s);
        if (s instanceof DeclStmt) {
            for (DeclItem it : ((DeclStmt) s).items) {
                expandTypes(it, b, true);
                // LIKE is expanded once every declaration is known, since its structure may be declared later
                if (containsLike(it)) pendingLike.add(new Object[] {it, b, ctx});
                else declareItem(it, b, ctx, null, null, null);
            }
        } else if (s instanceof ProcStmt) {
            if (!(ctx instanceof Proc)) throw new CompileError(s.line, "a procedure cannot be defined inside an ON-unit");
            buildProc((ProcStmt) s, b, (Proc) ctx);
        } else if (s instanceof BeginStmt) {
            BeginStmt bs = (BeginStmt) s;
            bs.block = new Block(b);
            beginBlocks.computeIfAbsent(ctx, k -> new ArrayList<>()).add(bs.block);
            declareBlock(bs.body, bs.block, ctx);
        } else if (s instanceof DoStmt) {
            declare(((DoStmt) s).body, b, ctx);
        } else if (s instanceof IfStmt) {
            declareStmt(((IfStmt) s).then, b, ctx);
            declareStmt(((IfStmt) s).otherwise, b, ctx);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) declareStmt(w.body, b, ctx);
            declareStmt(((SelectStmt) s).otherwise, b, ctx);
        } else if (s instanceof OnStmt) {
            OnStmt o = (OnStmt) s;
            if (o.system) return;
            OnUnit u = new OnUnit();
            u.id = onUnits.size() + 1;
            u.node = o;
            u.lexParent = ctx;
            u.method = "$on" + u.id;
            o.unit = u;
            onUnits.add(u);
            unitBlocks.put(u, b);
            declareStmt(o.body, b, u);
        }
    }

    static void jsonAttrs(Var v, DeclItem it) {
        v.rawName = it.rawName != null ? it.rawName : it.name;
        v.jsonName = it.attrs.jsonName;
        v.jsonOmit = it.attrs.jsonOmit;
        v.xmlName = it.attrs.xmlName;
        v.optional = it.attrs.optional;
        v.valueList = it.attrs.valueList;
        v.dimacross = it.attrs.dimacross;
        v.list = it.attrs.list;
        v.locatesName = it.attrs.locatesName;
        v.offsetArea = it.attrs.offsetArea;
        if (v.dimacross && it.members.isEmpty() && it.attrs.like == null)
            throw new CompileError(it.line, "DIMACROSS is for a structure, and " + it.name + " is not one");
        if (v.dimacross && it.dims == null)
            throw new CompileError(it.line, it.name + " is DIMACROSS but has no dimension: give " + it.name + "(n) DIMACROSS or DIMACROSS(n)");
        if (v.locatesName != null && !it.attrs.isOffset)
            throw new CompileError(it.line, "LOCATES is for an OFFSET, and " + it.name + " is not one");
        v.rangeLo = it.attrs.rangeLo;
        v.rangeHi = it.attrs.rangeHi;
        if (v.jsonOmit && !it.members.isEmpty())
            throw new CompileError(it.line, "JSONOMIT cannot be given for a structure (" + it.name + "), only for its members");
    }

    /** root: the level-1 structure this item is a member of (null for a level-1 item) */
    /** outer: the dimensions a member inherits from the arrays of structures that contain it */
    void declareItem(DeclItem it, Block b, Ctx ctx, String prefix, Var root, List<Bound> outer) {
        if (it.attrs.optional && root != null)
            throw new CompileError(it.line, "OPTIONAL is for parameters, not for a member of a structure (" + it.name + ")");
        List<Bound> dims = it.dims;
        if (outer != null) {
            dims = new ArrayList<>(outer);
            if (it.dims != null) dims.addAll(it.dims);
        }
        Attrs a = it.attrs;
        if (a.builtin) {
            b.builtins.add(it.name);
            return;
        }
        if (a.condition) {
            // DECLARE U0 CONDITION; names a condition for ON / SIGNAL CONDITION(U0): no storage
            if (root != null || it.dims != null || !it.members.isEmpty())
                throw new CompileError(it.line, "CONDITION " + it.name + " must be a level-1 name without dimensions");
            return;
        }
        if (a.generic != null) {
            if (root != null || it.dims != null || !it.members.isEmpty())
                throw new CompileError(it.line, "GENERIC " + it.name + " must be a level-1 name without dimensions");
            if (b.generics.containsKey(it.name)) throw new CompileError(it.line, it.name + " is declared twice in the same block");
            b.generics.put(it.name, a.generic);
            return;
        }
        if (it.members.isEmpty()) a = withDefaults(a, it.name, b);
        if (a.union && it.members.isEmpty()) throw new CompileError(it.line, "UNION " + it.name + " needs members (alternatives)");
        String qual = prefix == null ? it.name : prefix + "." + it.name;
        boolean isParam = root == null && ctx instanceof Proc && b == ((Proc) ctx).block
                && ((Proc) ctx).node != null && paramNames(((Proc) ctx)).contains(it.name);
        if (!a.isFile && (!a.fileAttrs.isEmpty() || a.env != null)) a.isFile = true; // PRINT, RECORD ... imply FILE
        if (a.entry && !a.variable && !isParam && dims != null) a.variable = true; // an array of entries holds ENTRY values
        if (a.isFile && !a.variable && !isParam && dims != null) a.variable = true; // and an array of files, FILE values
        if (a.entry && root != null) a.variable = true; // an ENTRY member of a structure holds an ENTRY value
        if (a.entry && a.init != null && !isParam) a.variable = true; // and so does an ENTRY with INITIAL
        if (a.entry && !a.variable && !isParam) {
            declareEntry(it, b);
            return;
        }
        if (a.isFile && root != null) throw new CompileError(it.line, "a structure member cannot be a FILE");
        if (a.external && a.based) throw new CompileError(it.line, qual + " cannot be both EXTERNAL and BASED");
        if (a.external && root != null) throw new CompileError(it.line, "EXTERNAL goes on the level-1 name of a structure");
        List<Var> same = b.byName.get(it.name);
        if (same != null) for (Var v : same)
            if (v.qual.equals(qual)) throw new CompileError(it.line, qual + " is declared twice in the same block");
        boolean top = root == null;
        if (!top && (a.controlled || a.based))
            throw new CompileError(it.line, "CONTROLLED and BASED go on the level-1 name of a structure, not on member " + qual);
        if (a.controlled && a.based) throw new CompileError(it.line, qual + " cannot be both CONTROLLED and BASED");
        if ((a.controlled || a.based) && a.isStatic)
            throw new CompileError(it.line, qual + " cannot be STATIC and " + (a.controlled ? "CONTROLLED" : "BASED"));
        if (a.defined != null) {
            if (!top) throw new CompileError(it.line, "DEFINED goes on a level-1 name, not on member " + qual);
            if (a.based || a.controlled || a.isStatic || a.external || isParam || a.init != null)
                throw new CompileError(it.line, qual + " is DEFINED: it has no storage of its own, so it cannot be"
                        + " BASED, CONTROLLED, STATIC, EXTERNAL, a parameter, or have INITIAL");
            if (a.position != null && !it.members.isEmpty())
                throw new CompileError(it.line, "POSITION applies to a CHARACTER or BIT string DEFINED on another");
        } else if (a.position != null) {
            throw new CompileError(it.line, "POSITION can be given only with DEFINED");
        }
        if (!it.members.isEmpty()) {
            if (a.any() || a.init != null) throw new CompileError(it.line, "structure " + qual + " cannot have data attributes");
            Var sv = new Var();
            sv.structure = true;
            sv.name = it.name;
            sv.qual = qual;
            jsonAttrs(sv, it);
            sv.owner = ctx;
            sv.line = it.line;
            sv.type = Type.VOID;
            sv.declBlock = b;
            sv.leaves = new ArrayList<>();
            sv.dims = dims;
            sv.decl = it;
            if (top) {
                sv.root = sv;
                sv.definedBase = a.defined;
                sv.external = a.external;
                sv.isStatic = a.isStatic || (a.external && !a.controlled);
                sv.controlled = a.controlled;
                sv.based = a.based;
                sv.basedPtr = a.basedPtr;
                if (isParam) {
                    // a structure parameter: its members are located by a hidden POINTER parameter
                    if (a.based || a.controlled || a.isStatic || a.external || a.defined != null)
                        throw new CompileError(it.line, "parameter " + qual + " cannot be BASED, CONTROLLED, STATIC, EXTERNAL or DEFINED");
                    Var pv = new Var();
                    pv.name = pv.qual = "PLI$SP_" + it.name;
                    pv.type = Type.PTR;
                    pv.owner = ctx;
                    pv.id = nextId++;
                    pv.line = it.line;
                    pv.root = pv;
                    pv.leaves = new ArrayList<>(List.of(pv));
                    pv.declBlock = b;
                    pv.javaName = sanitize(pv.qual) + "$" + pv.id;
                    b.add(pv);
                    allVars.add(pv);
                    sv.structPtr = pv;
                    pv.structOf = sv;
                    pv.optional = a.optional;
                    sv.based = true;
                    Ref pr = new Ref(new ArrayList<>(List.of(pv.qual)), null);
                    pr.line = it.line;
                    sv.basedPtr = pr;
                }
            } else {
                sv.root = root;
                sv.isStatic = root.isStatic || a.isStatic;
                sv.controlled = root.controlled;
                sv.based = root.based;
            }
            b.byName.computeIfAbsent(sv.name, k -> new ArrayList<>()).add(sv);
            Var r = top ? sv : root;
            if (a.union) {
                declareUnion(it, sv, b, ctx, qual, r, dims, top);
                return;
            }
            sv.alignInh = top ? 0 : inhAlign;
            int savedAlign = inhAlign;
            inhAlign = a.align != 0 ? a.align : sv.alignInh;
            try {
                int first = r.leaves.size();
                for (DeclItem m : it.members) {
                    int before = r.leaves.size();
                    declareItem(m, b, ctx, qual, r, dims);
                    if (!top) sv.leaves.addAll(r.leaves.subList(before, r.leaves.size()));
                }
                if (it.dims != null && it.dims.stream().anyMatch(x -> x.refer != null)) {
                    // an array of structures with (e REFER(n)) bounds: each member's allocation stores them into n
                    if (top || !root.based)
                        throw new CompileError(it.line, "REFER can be used only in a member of a BASED structure (" + qual + ")");
                    int outerDims = dims.size() - it.dims.size();
                    for (Var l : r.leaves.subList(first, r.leaves.size())) {
                        if (l.boundRefers == null) l.boundRefers = new ArrayList<>();
                        while (l.boundRefers.size() < l.dims.size()) l.boundRefers.add(null);
                        for (int k = 0; k < it.dims.size(); k++) {
                            Bound bd = it.dims.get(k);
                            if (bd.refer != null) l.boundRefers.set(outerDims + k, referMember(l, bd.refer, it.line));
                        }
                    }
                }
            } finally {
                inhAlign = savedAlign;
            }
            if (top && sv.structPtr != null) sv.structPtr.structLeaves = sv.leaves;
            return;
        }
        Var v = new Var();
        v.name = it.name;
        v.qual = qual;
        jsonAttrs(v, it);
        v.type = typeOf(a, it.name, it.line);
        v.dims = dims;
        v.init = a.init;
        if (a.handleType != null && v.type.handleOf() == null)
            throw new CompileError(it.line, "HANDLE " + a.handleType + " gives the whole type of " + qual);
        v.owner = ctx;
        v.id = nextId++;
        v.line = it.line;
        v.declBlock = b;
        if (top) {
            v.root = v;
            v.leaves = new ArrayList<>();
            v.isStatic = a.isStatic;
            v.controlled = a.controlled;
            v.based = a.based;
            v.basedPtr = a.basedPtr;
            v.external = a.external && !a.isFile && !a.entry;
            if (v.external && !v.controlled) v.isStatic = true;
        } else {
            v.root = root;
            v.isStatic = a.isStatic || root.isStatic;
            v.controlled = root.controlled;
            v.based = root.based;
            v.external = root.external;
        }
        if (a.isFile && !a.variable && !isParam) {
            // a file constant (a FILE parameter is made a variable by buildProc)
            v.fileConst = true;
            v.isStatic = true;
            v.external = !a.internal;
            v.fileAttrs = a.fileAttrs;
            v.env = a.env;
            if (v.init != null) throw new CompileError(it.line, "file " + qual + " cannot have INITIAL");
            if (a.controlled || a.based) throw new CompileError(it.line, "a file constant cannot be CONTROLLED or BASED");
        }
        if (a.entry) v.sig = entrySig(a, it.name, it.line);
        if (top && a.defined != null) {
            v.definedBase = a.defined;
            v.position = a.position;
            if (a.isFile || a.entry || !v.type.isData())
                throw new CompileError(it.line, "only problem data (numbers and strings) can be DEFINED");
        }
        if (a.strLenRefer != null || (it.dims != null && it.dims.stream().anyMatch(x -> x.refer != null)))
            declareRefer(v, a, it, qual);
        else if (a.strLenExpr != null) {
            if (v.root != v || v.param || v.isStatic || v.isDefined() || v.external)
                throw new CompileError(it.line, qual + ": a string length given by an expression is allowed only for an AUTOMATIC,"
                        + " CONTROLLED or BASED scalar or array (or 'expression REFER(name)' in a BASED structure)");
            v.autoLen = a.strLenExpr;
        }
        v.recIndex = v.root.leaves.size();
        v.root.leaves.add(v);
        Kind k = v.type.kind;
        if (v.init != null && (k == Kind.EVENT || k == Kind.TASK || k == Kind.AREA || k == Kind.FILE))
            throw new CompileError(it.line, v.type + " variable " + qual + " cannot have INITIAL");
        v.isField = !v.based && !v.isDefined() && (v.isStatic || v.controlled || (ctx instanceof Proc && ((Proc) ctx).isMain));
        v.javaName = sanitize(qual) + "$" + v.id;
        b.add(v);
        if (!v.isDefined()) allVars.add(v);
    }
}
