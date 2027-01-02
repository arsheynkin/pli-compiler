package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Resolution of storage and tasking statements.
 */
abstract class ResolveStorageStmts extends ResolveArrays {
    // ============================================== storage and tasking statements

    /** The level-1 variable named in ALLOCATE / FREE / ALLOCATION. */
    Var storageVar(Ref r, Block b, String what) {
        Object s = lookup(r, b);
        if (!(s instanceof Var)) throw new CompileError(r.line, what + ": " + r.fullName() + " is not a declared variable");
        Var v = (Var) s;
        if (v.root != v)
            throw new CompileError(r.line, what + " needs a level-1 name: " + v.qual + " is part of structure " + v.root.qual);
        if (!v.controlled && !v.based)
            throw new CompileError(r.line, what + " " + v.qual + ": only CONTROLLED and BASED variables can be "
                    + (what.equals("FREE") ? "freed" : "allocated"));
        return v;
    }

    Var variableOf(Expr e, Kind k, String what, int line) {
        if (!(e instanceof Ref) || (((Ref) e).kind != RefKind.SCALAR && ((Ref) e).kind != RefKind.ELEMENT))
            throw new CompileError(line, what + " must be a variable");
        if (e.type.kind != k) throw new CompileError(line, what + " must be " + (k == Kind.AREA ? "an AREA" : "a " + k)
                + " variable (it is " + e.type + ")");
        return ((Ref) e).var;
    }

    void resolveAllocate(AllocItem it, Block b, Ctx ctx) {
        Var v = storageVar(it.target, b, "ALLOCATE");
        it.var = v;
        if (it.dims != null) {
            if (v.structure || !v.isArray()) throw new CompileError(it.line, "ALLOCATE " + v.qual + ": bounds can be given only for an array");
            if (it.dims.size() != v.dims.size())
                throw new CompileError(it.line, "ALLOCATE gives " + n(it.dims.size(), "bound") + ", but " + v.qual + " has "
                        + n(v.dims.size(), "dimension"));
            for (Bound bd : it.dims) {
                if (bd.star) throw new CompileError(it.line, "ALLOCATE cannot use (*) bounds");
                if (bd.lo != null) needInteger(resolveExpr(bd.lo, b, ctx, false), bd.lo.line, "array bound");
                needInteger(resolveExpr(bd.hi, b, ctx, false), bd.hi.line, "array bound");
            }
        }
        if (it.charLen == null && v.autoLen != null) {
            // DCL S CHAR(LENGTH(E)) CONTROLLED: the length is computed by each ALLOCATE
            it.charLen = copyExpr(v.autoLen);
            it.charLen.line = it.line;
        }
        if (it.charLen != null) {
            if (v.structure || v.type.kind != Kind.CHAR || v.type.len >= 0)
                throw new CompileError(it.line, "CHAR(n) in ALLOCATE is allowed only for a CHAR(*) variable");
            needInteger(resolveExpr(it.charLen, b, ctx, false), it.line, "string length");
        }
        if (it.init != null) {
            if (v.structure) throw new CompileError(it.line, "ALLOCATE " + v.qual + " INITIAL: give INITIAL to the members of a structure in their declarations");
            resolveInit(v, it.init, b, ctx);
        }
        for (Var leaf : v.leaves) {
            boolean own = leaf == v;
            resolveCreation(leaf, own && it.dims != null ? null : leaf.dims, ctx, it.line);
            if (leaf.lenExpr != null) needInteger(resolveExpr(leaf.lenExpr, leaf.declBlock, ctx, false), it.line, "string length");
            if (leaf.type.len < 0 && !(own && it.charLen != null) && leaf.lenExpr == null
                    && (leaf.type.isString() || leaf.type.kind == Kind.AREA))
                throw new CompileError(it.line, "ALLOCATE " + leaf.qual + ": the length is (*), so give it, e.g. ALLOCATE "
                        + leaf.qual + " CHAR(n)");
        }
        if (v.controlled) {
            if (it.set != null || it.in != null)
                throw new CompileError(it.line, "SET and IN apply only to BASED variables; " + v.qual + " is CONTROLLED");
            return;
        }
        if (it.set == null) {
            if (v.basedPtr == null)
                throw new CompileError(it.line, "ALLOCATE " + v.qual + " needs SET(pointer): it is BASED without a default pointer");
            Expr d = copyExpr(v.basedPtr);
            if (!(d instanceof Ref))
                throw new CompileError(it.line, "the BASED pointer of " + v.qual + " is not a variable; use ALLOCATE ... SET(p)");
            it.set = (Ref) d;
            resolveTarget(it.set, v.declBlock, ctx);
        } else {
            resolveTarget(it.set, b, ctx);
        }
        variableOf(it.set, Kind.PTR, "SET(...)", it.line);
        if (it.in != null) {
            resolveExpr(it.in, b, ctx, false);
            variableOf(it.in, Kind.AREA, "IN(...)", it.line);
        }
        it.temp = temp(Type.PTR, ctx);
    }

    void resolveFree(FreeItem it, Block b, Ctx ctx) {
        Var v = storageVar(it.target, b, "FREE");
        it.var = v;
        if (v.controlled) {
            if (it.target.qualifier != null) throw new CompileError(it.line, v.qual + " is CONTROLLED; it cannot be pointer-qualified");
            if (it.in != null) throw new CompileError(it.line, "IN applies only to BASED variables; " + v.qual + " is CONTROLLED");
            return;
        }
        resolveQualifier(it.target, v, b, ctx);
        if (it.in != null) {
            resolveExpr(it.in, b, ctx, false);
            variableOf(it.in, Kind.AREA, "IN(...)", it.line);
        }
    }

    void resolveWait(WaitStmt w, Block b, Ctx ctx) {
        if (w.thread != null) {
            resolveExpr(w.thread, b, ctx, false);
            variableOf(w.thread, Kind.TASK, "THREAD(...)", w.line);
            return;
        }
        for (Expr e : w.events) {
            Type t = resolveExpr(e, b, ctx, true);
            if (t.kind != Kind.EVENT) throw new CompileError(w.line, "WAIT needs EVENT variables (or arrays of them); "
                    + "this item is " + (t.kind == Kind.VOID ? "not a value" : "a " + t));
        }
        if (w.count != null) needInteger(resolveExpr(w.count, b, ctx, false), w.line, "WAIT count");
    }

    void resolveTaskOptions(CallStmt c, Block b, Ctx ctx) {
        usesTasks = true;
        if (ctx instanceof OnUnit) throw new CompileError(c.line, "a task cannot be started from an ON-unit");
        if (c.taskVar != null) {
            resolveExpr(c.taskVar, b, ctx, false);
            variableOf(c.taskVar, Kind.TASK, "the task name", c.line);
        }
        if (c.eventVar != null) {
            resolveExpr(c.eventVar, b, ctx, false);
            variableOf(c.eventVar, Kind.EVENT, "EVENT(...)", c.line);
        }
        if (c.priority != null) needInteger(resolveExpr(c.priority, b, ctx, false), c.line, "PRIORITY");
    }

    void resolveReturn(ReturnStmt r, Block b, Ctx ctx) {
        if (ctx instanceof OnUnit) {
            if (r.value != null) throw new CompileError(r.line, "RETURN with a value inside an ON-unit");
            return;
        }
        Proc p = (Proc) ctx;
        if (r.value != null) {
            if (p.ret.kind == Kind.VOID)
                throw new CompileError(r.line, "procedure " + p.name + " has no RETURNS attribute, so RETURN cannot give a value");
            checkAssignable(resolveExpr(r.value, b, ctx, false), p.ret, r.line, true);
        } else if (p.ret.kind != Kind.VOID) {
            throw new CompileError(r.line, "function " + p.name + " must RETURN a value");
        }
    }

    void resolveGoto(GotoStmt g, Block b, Ctx ctx) {
        if (g.targetExpr == null && findLabel(ctx, g.target) == null && lookup(new Ref(new ArrayList<>(List.of(g.target)), null), b) instanceof Var) {
            Ref r = new Ref(new ArrayList<>(List.of(g.target)), null);
            r.line = g.line;
            g.targetExpr = r;
        }
        if (g.targetExpr != null) {
            Type t = resolveExpr(g.targetExpr, b, ctx, false);
            if (t.kind != Kind.LABEL)
                throw new CompileError(g.line, "GO TO needs a label or a LABEL variable (" + ((Ref) g.targetExpr).fullName() + " is " + Type.an(t) + ")");
            return;
        }
        for (Ctx c = ctx; c != null; c = c.lexParent) {
            LabelInfo li = c.labels.get(g.target);
            if (li != null) {
                g.info = li;
                if (c != ctx) {
                    g.nonLocal = true;
                    li.nonLocalTarget = true;
                    c.needsGotoHandler = true;
                }
                return;
            }
        }
        throw new CompileError(g.line, "label " + g.target + " is not defined");
    }

    void resolvePut(PutStmt s, Block b, Ctx ctx) {
        if (s.file != null) resolveFile(s.file, b, ctx, "PUT FILE");
        if (s.string != null) {
            resolveTarget(s.string, b, ctx);
            if (s.string.kind == RefKind.ARRAY || (s.string.type.kind != Kind.CHAR && s.string.kind != RefKind.BUILTIN))
                throw new CompileError(s.line, "PUT STRING needs a CHARACTER variable");
            if (s.hasSkip || s.page || s.lineNo != null)
                throw new CompileError(s.line, "SKIP, PAGE and LINE cannot be used with PUT STRING");
        }
        s.fileTemp = temp(Type.FILE, ctx);
        if (s.lineNo != null) needInteger(resolveExpr(s.lineNo, b, ctx, false), s.line, "LINE number");
        if (s.skip != null) needInteger(resolveExpr(s.skip, b, ctx, false), s.line, "SKIP count");
        if ("DATA".equals(s.mode)) {
            s.dataTargets = dataTargets(s.items, b, ctx, false, s.line);
            return;
        }
        resolveDataItems(s.items, b, ctx, false);
        for (EditPart ep : s.edit) {
            resolveDataItems(ep.items, b, ctx, false);
            for (Expr e : ep.fexprs) needInteger(resolveExpr(e, b, ctx, false), s.line, "a format width or repetition factor");
        }
    }

    void resolveGet(GetStmt g, Block b, Ctx ctx) {
        if (g.file != null) resolveFile(g.file, b, ctx, "GET FILE");
        if (g.string != null) {
            Type t = resolveExpr(g.string, b, ctx, false);
            checkAssignable(t, Type.CHARVAR, g.line, false);
            if (g.skip) throw new CompileError(g.line, "SKIP cannot be used with GET STRING");
        }
        if (g.skipCount != null) needInteger(resolveExpr(g.skipCount, b, ctx, false), g.line, "SKIP count");
        if (g.copy && g.string != null) throw new CompileError(g.line, "COPY cannot be used with GET STRING");
        if (g.copyFile != null) resolveFile(g.copyFile, b, ctx, "GET ... COPY");
        g.temp = temp(Type.CHARVAR, ctx);
        g.fileTemp = temp(Type.FILE, ctx);
        if ("DATA".equals(g.mode)) {
            g.dataTargets = dataTargets(g.items, b, ctx, true, g.line);
            g.dataTemp = temp(Type.FILE, ctx);
            return;
        }
        resolveDataItems(g.items, b, ctx, true);
        for (EditPart ep : g.edit) {
            resolveDataItems(ep.items, b, ctx, true);
            for (Expr e : ep.fexprs) needInteger(resolveExpr(e, b, ctx, false), g.line, "a format width or repetition factor");
        }
    }

    /**
     * The data list of GET DATA or PUT DATA as the variables it names: scalars, arrays and (for PUT)
     * array elements; a structure stands for its members. No list: every variable known in the block.
     */
    List<Ref> dataTargets(List<DataItem> items, Block b, Ctx ctx, boolean forGet, int line) {
        String verb = forGet ? "GET DATA" : "PUT DATA";
        List<Ref> out = new ArrayList<>();
        if (items.isEmpty()) {
            Set<String> seen = new HashSet<>();
            for (Block x = b; x != null; x = x.parent) {
                for (Var v : x.vars) {
                    if (v.structure || v.type == null || !v.type.isData() || v.based || v.controlled || v.fileConst) continue;
                    String top = v.qual.contains(".") ? v.qual.substring(0, v.qual.indexOf('.')) : v.qual;
                    if (!seen.add(v.qual) || (x != b && declaredBelow(top, b, x))) continue;
                    Ref r = new Ref(new ArrayList<>(java.util.Arrays.asList(v.qual.split("\\."))), null);
                    r.line = line;
                    resolveRef(r, b, ctx, true, false);
                    if (r.var == v) out.add(r);
                }
            }
            if (out.isEmpty()) throw new CompileError(line, verb + " without a data list: no variables are known here");
            return out;
        }
        for (DataItem di : items) {
            if (di.group != null) throw new CompileError(di.line, verb + " cannot have a repetitive specification (DO ...)"
                    + " in its data list; name the array instead");
            if (!(di.expr instanceof Ref)) throw new CompileError(di.line, verb + " items must be variables");
            Ref r = (Ref) di.expr;
            Object uv = lookup(r, b);
            String unionName = !forGet && uv instanceof Var && ((Var) uv).unionBits != null && !((Var) uv).structure
                    && (((Var) uv).dims == null || r.args != null && r.args.size() == ((Var) uv).dims.size()) ? ((Var) uv).qual : null;
            resolveRef(r, b, ctx, true, false, true);
            if (unionName != null && r.kind == RefKind.BUILTIN) {
                // PICT.X= : a member of a UNION, written as its value
                r.dataName = unionName;
                if (!r.type.isData()) throw new CompileError(di.line, verb + ": a " + r.type + " cannot be transmitted");
                out.add(r);
                continue;
            }
            if (r.kind == RefKind.STRUCT) {
                for (Var leaf : r.var.leaves) {
                    if (r.args != null && extraDims(r, leaf) > 0)
                        throw new CompileError(di.line, verb + "(" + r.fullName() + "(...)): member " + leaf.qual
                                + " is itself an array; name the members instead");
                    Ref lr = leafRef(r, leaf, new ArrayList<>(), di.line);
                    if (r.defaultQual) lr.qualifier = null;
                    resolveRef(lr, b, ctx, true, false);
                    checkDataTarget(lr, verb, di.line);
                    out.add(lr);
                }
                continue;
            }
            if (r.kind == RefKind.ELEMENT && forGet)
                throw new CompileError(di.line, "GET DATA names whole variables, not elements such as " + r.fullName()
                        + "(...): the input says which element, as in " + r.fullName() + "(2)=5;");
            checkDataTarget(r, verb, di.line);
            out.add(r);
        }
        return out;
    }

    static boolean declaredBelow(String name, Block from, Block upTo) {
        for (Block y = from; y != upTo; y = y.parent) if (y.byName.containsKey(name)) return true;
        return false;
    }

    static void checkDataTarget(Ref r, String verb, int line) {
        if (r.kind != RefKind.SCALAR && r.kind != RefKind.ELEMENT && r.kind != RefKind.ARRAY)
            throw new CompileError(line, verb + ": " + r.fullName() + " is not a variable");
        if (!r.type.isData()) throw new CompileError(line, verb + ": a " + r.type + " cannot be transmitted");
    }

    /** READ / WRITE / REWRITE / DELETE */
    /**
     * READ FILE(f) SET(p): ALLOCATE x SET(p); READ FILE(f) INTO(p->x), x being the BASED variable declared BASED(p).
     * LOCATE x FILE(f) [SET(p)]: ALLOCATE x [SET(p)]; then the allocation is the file's next record, written later.
     */
    void expandLocate(RecordStmt s, Block b) {
        Ref x;
        if (s.verb.equals("READ")) {
            if (!(s.set instanceof Ref)) throw new CompileError(s.line, "SET needs a pointer variable");
            Var v = basedOn(s.set, b);
            if (v == null)
                throw new CompileError(s.line, "READ ... SET(" + s.set.fullName() + "): no BASED variable is declared BASED("
                        + s.set.fullName() + "), so the layout of the record is not known");
            x = new Ref(new ArrayList<>(List.of(v.name)), null);
            x.line = s.line;
        } else {
            x = s.data;
            if (x.qualifier != null || x.args != null)
                throw new CompileError(s.line, "LOCATE needs the name of a BASED variable (LOCATE X FILE(F) SET(P))");
        }
        AllocateStmt al = new AllocateStmt();
        al.line = s.line;
        AllocItem it = new AllocItem();
        it.line = s.line;
        it.target = (Ref) copyExpr(x);
        if (s.set != null) it.set = (Ref) copyExpr(s.set);
        al.items.add(it);
        RecordStmt rs = new RecordStmt(s.verb.equals("READ") ? "READ" : "LOCATE#");
        rs.line = s.line;
        rs.file = s.file;
        rs.key = s.key;
        rs.keyTo = s.keyTo;
        Ref d = (Ref) copyExpr(x);
        if (s.set != null) d.qualifier = copyExpr(s.set);
        rs.data = d;
        s.expanded = new ArrayList<>(List.of(al, rs));
    }

    /** the BASED variable whose declaration names p: BASED(P), for READ SET(P) */
    Var basedOn(Ref p, Block b) {
        String want = p.fullName();
        for (Block x = b; x != null; x = x.parent) {
            for (List<Var> l : x.byName.values()) for (Var v : l) {
                if (v.root == v && v.based && v.basedPtr instanceof Ref && ((Ref) v.basedPtr).fullName().equals(want)
                        && ((Ref) v.basedPtr).args == null && v.structPtr == null)
                    return v;
            }
        }
        return null;
    }

    void resolveRecord(RecordStmt s, Block b, Ctx ctx) {
        if (s.event != null) {
            Type et = resolveExpr(s.event, b, ctx, false);
            if (et.kind != Kind.EVENT) throw new CompileError(s.line, "EVENT(" + s.event.fullName() + ") needs an EVENT variable");
        }
        if (s.ignore != null) needInteger(resolveExpr(s.ignore, b, ctx, false), s.line, "IGNORE count");
        if (s.set != null || s.verb.equals("LOCATE")) {
            if (s.expanded == null) expandLocate(s, b);
            for (Stmt x : s.expanded) resolveStmt(x, b, ctx);
            return;
        }
        resolveFile(s.file, b, ctx, s.verb);
        if (s.key != null) checkAssignable(resolveExpr(s.key, b, ctx, false), Type.CHARVAR, s.line, false);
        if (s.keyTo != null) {
            resolveTarget(s.keyTo, b, ctx);
            if (s.keyTo.kind == RefKind.ARRAY) throw new CompileError(s.line, "KEYTO needs a scalar variable");
            checkAssignable(Type.CHARVAR, s.keyTo.type, s.line, false);
        }
        if (s.data == null) return;
        String what = s.verb.equals("READ") ? "INTO" : s.verb.equals("LOCATE#") ? "LOCATE" : "FROM";
        Ref r = s.data;
        Object uv = s.event == null ? lookup(r, b) : null;
        if (uv instanceof Var && ((Var) uv).unionBits != null && !((Var) uv).structure && ((Var) uv).dims == null
                && r.args == null && (s.verb.equals("READ") || s.verb.equals("WRITE") || s.verb.equals("REWRITE"))) {
            // INTO(R) / FROM(R) for a member R of a UNION: through a variable of R's type
            Var m = (Var) uv;
            Ref tmp = hiddenVar(m.type, s.line);
            RecordStmt x = new RecordStmt(s.verb);
            x.line = s.line;
            x.file = s.file;
            x.data = tmp;
            x.key = s.key;
            x.keyTo = s.keyTo;
            x.ignore = s.ignore;
            Ref t2 = (Ref) copyExpr(tmp);
            AssignStmt as = s.verb.equals("READ") ? new AssignStmt(new ArrayList<>(List.of(r)), t2)
                    : new AssignStmt(new ArrayList<>(List.of(t2)), r);
            as.line = s.line;
            s.expanded = s.verb.equals("READ") ? new ArrayList<>(List.of(x, as)) : new ArrayList<>(List.of(as, x));
            s.file = null;
            s.key = null;
            s.keyTo = null;
            s.ignore = null;
            for (Stmt y : s.expanded) resolveStmt(y, b, ctx);
            return;
        }
        resolveRef(r, b, ctx, true, false, true);
        if (r.kind == RefKind.ELEMENT)
            throw new CompileError(s.line, what + " needs an unsubscripted variable (a scalar, array or structure), not an array element");
        if (r.kind != RefKind.SCALAR && r.kind != RefKind.ARRAY && r.kind != RefKind.STRUCT)
            throw new CompileError(s.line, what + "(" + r.fullName() + "): not a variable");
        if (r.kind == RefKind.STRUCT && r.type == null) r.type = Type.VOID;
        if (r.kind == RefKind.STRUCT && r.var.isDefined() || r.kind == RefKind.STRUCT && r.var.definedBase != null)
            throw new CompileError(s.line, what + "(" + r.fullName() + "): a DEFINED structure cannot be transmitted; transmit"
                    + " its base " + r.var.definedBase.fullName());
        if (r.kind == RefKind.STRUCT && r.var.dims != null && r.args != null)
            throw new CompileError(s.line, what + "(" + r.fullName() + "): an element of an array of structures cannot be"
                    + " transmitted; transmit the whole array, or copy the element to a structure (T = " + r.var.qual + "(I);)");
        if (r.var.fileConst) throw new CompileError(s.line, what + "(" + r.fullName() + "): a file cannot be transmitted");
        List<Var> leaves = r.kind == RefKind.STRUCT ? r.var.leaves : List.of(r.var);
        s.leaves = leaves;
        StringBuilder layout = new StringBuilder();
        for (Var v : leaves) {
            if (!(v.based && r.kind == RefKind.STRUCT) && !v.based && !v.structure) noteVar(v, ctx, s.line);
            if (layout.length() > 0) layout.append(',');
            layout.append(layoutItem(v.type, v.qual, s.line));
        }
        if (leaves.size() == 1 && !leaves.get(0).isArray() && leaves.get(0).type.kind == Kind.CHAR && leaves.get(0).type.varying)
            layout = new StringBuilder("L" + leaves.get(0).type.len);
        if (r.kind == RefKind.STRUCT && r.var.dims != null) layout.insert(0, "S" + r.var.dims.size() + "|");
        s.layout = layout.toString();
        String mapped = r.kind == RefKind.STRUCT ? mappedLayout(r.var) : null;
        if (mapped != null) s.layout = mapped;
    }

    /**
     * LOCATION(v): the byte offset of member v in its level-1 structure, as the structure is laid out
     * for record I/O and overlays (0 if v is not a member of a structure)
     */
    long bitLocationOf(Var v, String raw, int line) {
        Var root = v.root;
        String m = root == null || root == v ? null : mappedLayout(root);
        pli.runtime.Mapping mp = m == null ? null : pli.runtime.Mapping.of(m);
        if (mp == null) return 8 * locationOf(v, raw, line);
        if (root.dims != null && !root.dims.isEmpty())
            throw new CompileError(line, raw + "(" + v.qual + "): a member of an array of structures has no single offset");
        Var target = v;
        while (target.structure && target.leaves != null && !target.leaves.isEmpty()) target = target.leaves.get(0);
        int i = root.leaves.indexOf(target);
        if (i < 0) return 8 * locationOf(v, raw, line);
        return mp.leaves[i].base();
    }

    long locationOf(Var v, String raw, int line) {
        Var root = v.root;
        if (root == null || root == v) return 0;
        if (root.dims != null && !root.dims.isEmpty())
            throw new CompileError(line, raw + "(" + v.qual + "): a member of an array of structures has no single offset here,"
                    + " because each member of the array is stored as an array of its own");
        Var target = v;
        long extra = 0;
        while (true) {
            if (target.unionBits != null) {
                extra += target.unionOff / 8;
                target = target.unionBits;
                break;
            }
            if (!target.structure) break;
            if (target.leaves == null || target.leaves.isEmpty()) return extra;
            target = target.leaves.get(0);
        }
        long off = 0;
        for (Var l : root.leaves) {
            if (l == target) return off + extra;
            long count = 1;
            if (l.dims != null) {
                for (Bound bd : l.dims) {
                    Long lo = bd.lo == null ? Long.valueOf(1) : constValue(bd.lo), hi = bd.hi == null ? null : constValue(bd.hi);
                    if (bd.star || lo == null || hi == null)
                        throw new CompileError(line, raw + "(" + v.qual + "): " + l.qual + ", which comes before it, has bounds that are not constant");
                    count *= Math.max(hi - lo + 1, 0);
                }
            }
            String item;
            try {
                item = layoutItem(l.type, l.qual, line);
            } catch (CompileError e) {
                throw new CompileError(line, raw + "(" + v.qual + "): " + l.qual + ", which comes before it, is a " + l.type
                        + ", which has no byte layout here");
            }
            if (l.type.isString() && l.type.len < 0)
                throw new CompileError(line, raw + "(" + v.qual + "): " + l.qual + ", which comes before it, has a length that is not constant");
            off += count * pli.runtime.PFile.size(item);
        }
        throw new CompileError(line, "internal: " + raw + " of " + v.qual);
    }

    /** ALLCOMPARE: unresolved references to each elementary member of the structure x refers to */
    List<Ref> leafRefsOf(Expr x, Block b, Ctx ctx, String fn, int line) {
        if (!(x instanceof Ref)) throw new CompileError(line, fn + " needs structures as its arguments");
        Ref xr = (Ref) copyExpr(x);
        Object o = lookup(xr, b);
        if (!(o instanceof Var) || !((Var) o).structure) throw new CompileError(line, fn + " needs structures as its arguments");
        Var v = (Var) o;
        if (v.dims != null && (xr.args == null || xr.args.isEmpty())) throw new CompileError(line, fn + " needs structures, not arrays of structures");
        List<Ref> out = new ArrayList<>();
        int given = xr.args == null ? 0 : xr.args.size();
        for (Var leaf : v.leaves) {
            Ref lr = leafRef(xr, leaf, new ArrayList<>(), line);
            if (leaf.dims != null && leaf.dims.size() > given) arrayLeaves.put(lr, Boolean.TRUE);
            out.add(lr);
        }
        return out;
    }

    /** whether the leaf reference r (from leafRefsOf) is an array */
    boolean isArrayLeaf(Ref r) {
        return arrayLeaves.containsKey(r);
    }

    /**
     * The layout of structure s as IBM maps it (see pli.runtime.Mapping), or null: if IBM's mapping
     * is not asked for, or s holds an item that has no byte layout (UCHAR), a UNION, or a REFER length.
     */
    String mappedLayout(Var s) {
        if (!ibmMap || s == null || !s.structure || s.decl == null || s.leaves == null) return null;
        StringBuilder sb = new StringBuilder("M|");
        int[] k = {0};
        if (!mapNode(s.decl, s.alignInh, s.leaves, k, sb) || k[0] != s.leaves.size()) return null;
        return sb.toString();
    }

    boolean mapNode(DeclItem it, int inh, List<Var> leaves, int[] k, StringBuilder sb) {
        int al = it.attrs.align != 0 ? it.attrs.align : inh;
        if (it.attrs.union) return false;
        if (!it.members.isEmpty()) {
            sb.append('{').append(mapDims(it.dims));
            boolean first = true;
            for (DeclItem m : it.members) {
                if (!first) sb.append('~');
                first = false;
                if (!mapNode(m, al, leaves, k, sb)) return false;
            }
            sb.append('}');
            return true;
        }
        if (k[0] >= leaves.size()) return false;
        Var l = leaves.get(k[0]++);
        if (l.lenExpr != null || l.boundRefers != null || l.unionBits != null) return false;
        if ((l.type.kind == Kind.CHAR || l.type.kind == Kind.BIT) && l.type.len < 0) return false;
        String item;
        try {
            item = layoutItem(l.type, l.qual, 0);
        } catch (CompileError e) {
            return false;
        }
        // ALIGNED is the default, except for strings and pictures
        boolean str = l.type.kind == Kind.CHAR || l.type.kind == Kind.BIT || l.type.numericPic() || l.type.pic != null;
        boolean aligned = al == 1 || al == 0 && !str;
        sb.append(item.replace("~", "")).append(aligned ? "^" : "").append(mapDims(it.dims));
        return true;
    }

    static String mapDims(List<Bound> dims) {
        if (dims == null || dims.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < dims.size(); i++) {
            Bound bd = dims.get(i);
            if (i > 0) sb.append(':');
            Long lo = bd.lo == null ? Long.valueOf(1) : constValue(bd.lo), hi = bd.hi == null ? null : constValue(bd.hi);
            if (bd.star || lo == null || hi == null) sb.append('*');
            else sb.append(Math.max(hi - lo + 1, 0));
        }
        return sb.append(']').toString();
    }

    void resolveAssert(AssertStmt a, Block b, Ctx ctx) {
        String what = "ASSERT " + a.kind;
        if (a.test != null) {
            Type t = resolveExpr(a.test, b, ctx, false);
            if (!t.isData() || t.kind == Kind.CPLX)
                throw new CompileError(a.line, what + " needs a scalar computational value, converted to BIT");
        }
        if (a.actual != null) {
            for (Expr x : new Expr[] {a.actual, a.expected}) {
                Type t = resolveExpr(x, b, ctx, false);
                if (!t.isData())
                    throw new CompileError(a.line, "ASSERT COMPARE needs scalar computational values");
            }
            Binary c = new Binary(Parser.ASSERT_OPS.get(a.op), a.actual, a.expected);
            c.line = a.line;
            resolveExpr(c, b, ctx, false);
            if (c.operandType == null) throw new CompileError(a.line, "ASSERT COMPARE cannot compare these values");
            a.cmp = c;
        }
        if (a.text != null) {
            Type t = resolveExpr(a.text, b, ctx, false);
            if (!t.isString() && !t.isNumeric())
                throw new CompileError(a.line, what + ": TEXT needs a scalar CHARACTER value");
        }
        String name = packageName;
        if (name == null) {
            Symbols.Proc p = ctx.proc();
            while (p != null && p.parentProc != null) p = p.parentProc;
            name = p == null ? "" : p.name;
        }
        a.pkg = name.toUpperCase(java.util.Locale.ROOT);
    }

    /** the record layout item of a value of type t (see pli.runtime.PFile.encode) */
    static String layoutItem(Type t, String name, int line) {
        if (t.numericPic()) return "Q" + t.pic.replace(',', ';');
        if (t.binScale() != null) return "K" + t.bytes() + "." + t.binScale().q;
        if (t.kind == Kind.BIT && t.varying) return "U" + t.len;
        switch (t.kind) {
            case BIN: return t.decimalBase ? "P" + t.prec + ".0" : ((t.flags & Type.UNSIGNED) != 0 ? "W" : "B") + t.bytes();
            case DEC: return "P" + t.prec + "." + t.scale;
            case FLT: return "E" + (MAP_IBM.get() && (t.flags & Type.SHORT) != 0 ? 4 : t.bytes());
            case CHAR:
                // UCHAR: UTF-8 in 4 bytes a character (see pli.runtime.PFile.ucharBytes)
                if (t.uchar()) return ((t.flags & Type.VARZ) != 0 ? "N" : t.varying ? "D" : "R") + t.len;
                if (t.wide()) {
                    return ((t.flags & Type.VARZ) != 0 ? "Y" : t.varying ? "J" : "G") + t.len;
                }
                return ((t.flags & Type.VARZ) != 0 ? "Z" : t.varying ? "V" : "C") + t.len;
            case BIT: return "T" + t.len;
            case PTR: return "A" + t.bytes(); // POINTER, OFFSET and HANDLE: an address
            default:
                throw new CompileError(line, name + " is " + Type.an(t) + ", which cannot be transmitted by record I/O");
        }
    }

    /** an ENTRY value assigned or passed where an ENTRY with signature sig is expected */
    void checkEntryValue(Expr e, Proc sig, int line, String where) {
        if (!(e instanceof Ref)) throw new CompileError(line, "only an ENTRY can be " + where);
        Ref r = (Ref) e;
        Proc actual = r.kind == RefKind.ENTRYVAL ? r.proc : r.var != null ? r.var.sig : null;
        if (r.kind != RefKind.ENTRYVAL && (r.type == null || r.type.kind != Kind.ENTRY))
            throw new CompileError(line, "only an ENTRY can be " + where);
        if (sig == null || actual == null || !sig.checked || !actual.checked || noDesc(sig) || noDesc(actual)) return;
        String want = linkSig(sig.params, sig.ret), got = linkSig(actual.params, actual.ret);
        if (!sigMatches(want, got))
            throw new CompileError(line, r.fullName() + " has parameters " + pretty(actual.params, actual.ret)
                    + ", which do not match the ENTRY" + pretty(sig.params, sig.ret) + " it is " + where);
    }

    /** does an ENTRY have a parameter without a descriptor ('*')? */
    static boolean noDesc(Proc p) {
        for (Var v : p.params) if (v.noDesc) return true;
        return false;
    }

    /** does a call described by 'call' fit a procedure whose parameters are 'def'? ('*' lengths match any) */
    static boolean sigMatches(String call, String def) {
        if (call.equals(def)) return true;
        String[] a = split(call), d = split(def);
        if (a.length != d.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i].equals(d[i])) continue;
            String x = a[i], y = d[i];
            // an argument the caller may omit must be OPTIONAL in the procedure too (not the other way round)
            if (x.endsWith("?") && !y.endsWith("?")) return false;
            if (x.endsWith("?")) x = x.substring(0, x.length() - 1);
            if (y.endsWith("?")) y = y.substring(0, y.length() - 1);
            if (x.equals(y)) continue;
            if (y.contains("*")) {
                String pre = y.substring(0, y.indexOf('*'));
                String post = y.substring(y.indexOf('*') + 1);
                if (x.startsWith(pre) && x.endsWith(post) && x.length() > pre.length() + post.length()
                        && x.substring(pre.length(), x.length() - post.length()).matches("\\d+|\\*")) continue;
            }
            return false;
        }
        return true;
    }

    static String[] split(String sig) {
        int close = sig.indexOf(')');
        String params = sig.substring(1, close);
        String ret = sig.substring(close + 1);
        List<String> l = new ArrayList<>(params.isEmpty() ? List.of() : List.of(params.split(",")));
        l.add("=" + ret);
        return l.toArray(new String[0]);
    }

    void resolveDataItems(List<DataItem> items, Block b, Ctx ctx, boolean forGet) {
        expandStructItems(items, b, forGet ? "GET" : "PUT");
        for (int i = 0; i < items.size(); i++) {
            DataItem di = items.get(i);
            if (di.group == null && isStructRef(di.expr, b) && ((Ref) di.expr).args == null
                    && ((Var) lookup((Ref) di.expr, b)).dims != null) {
                // an array of structures: each element in turn (row-major order), member by member
                Ref sr = (Ref) di.expr;
                int n = ((Var) lookup(sr, b)).dims.size();
                List<Expr> idx = indexes(n, ctx, di.line);
                List<Expr> subs = new ArrayList<>();
                for (Expr x : idx) subs.add(copyExpr(x));
                Ref el = new Ref(new ArrayList<>(sr.names), subs);
                el.line = di.line;
                if (sr.qualifier != null) el.qualifier = copyExpr(sr.qualifier);
                el.defaultQual = sr.defaultQual;
                DataItem x = new DataItem();
                x.expr = el;
                x.line = di.line;
                for (int k = n - 1; k >= 0; k--) {
                    DoStmt d = new DoStmt();
                    d.line = di.line;
                    d.iterative = true;
                    d.var = (Ref) copyExpr(idx.get(k));
                    d.from = boundCall("LBOUND", (Ref) copyExpr(sr), k + 1, di.line);
                    d.to = boundCall("HBOUND", (Ref) copyExpr(sr), k + 1, di.line);
                    DataItem g = new DataItem();
                    g.group = new ArrayList<>(List.of(x));
                    g.loop = d;
                    g.line = di.line;
                    x = g;
                }
                items.set(i, x);
                int base = idxBase;
                idxBase += n;
                try {
                    resolveDataItems(new ArrayList<>(List.of(x)), b, ctx, forGet);
                } finally {
                    idxBase = base;
                }
                continue;
            }
            if (di.group == null && rankOf(di.expr, b) > 0 && !plainArray(di.expr, b)) {
                // an array expression or a cross section: its elements, in row-major order
                int n = rankOf(di.expr, b);
                DataItem g = arrayItem(di, b, ctx);
                items.set(i, g);
                int base = idxBase;
                idxBase += n;
                try {
                    resolveDataItems(new ArrayList<>(List.of(g)), b, ctx, forGet);
                } finally {
                    idxBase = base;
                }
                continue;
            }
            if (di.group != null) {
                resolveLoopHeader(di.loop, b, ctx);
                resolveDataItems(di.group, b, ctx, forGet);
                continue;
            }
            if (forGet) {
                if (!(di.expr instanceof Ref)) throw new CompileError(di.line, "GET items must be variables");
                Ref r = (Ref) di.expr;
                resolveRef(r, b, ctx, true, false);
                if (r.kind != RefKind.SCALAR && r.kind != RefKind.ELEMENT && r.kind != RefKind.ARRAY)
                    throw new CompileError(di.line, r.fullName() + " is not a variable");
                if (!r.type.isData()) throw new CompileError(di.line, "a " + r.type + " cannot be read by GET");
            } else {
                Type t = resolveExpr(di.expr, b, ctx, true);
                if (t.kind == Kind.VOID) throw new CompileError(di.line, "data item has no value");
                if (!t.isData() && !(t.kind == Kind.JOBJ && !(di.expr instanceof Ref && ((Ref) di.expr).kind == RefKind.ARRAY)))
                    throw new CompileError(di.line, "a " + t + " cannot be written by PUT");
            }
        }
    }
}
