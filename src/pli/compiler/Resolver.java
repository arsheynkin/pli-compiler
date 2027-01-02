package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.*;

import java.util.ArrayList;
import java.util.List;

/**
 * Semantic analysis: builds blocks and symbols, resolves every name, computes expression
 * types, and works out which enclosing-procedure variables each nested procedure needs.
 * Its parts are a chain of classes, from ResolverBase to this one; a part may call a method
 * of a later part through the abstract declarations in ResolverBase.
 */
final class Resolver extends ResolveCalls {
    Temp temp(Type t, Ctx ctx) {
        Temp x = new Temp(t);
        temps.computeIfAbsent(ctx, k -> new ArrayList<>()).add(x);
        return x;
    }

    void run(Program prog) {
        warnings.addAll(prog.warnings);
        packageName = prog.packageName;
        int mains = 0;
        for (ProcStmt ps : prog.procs) if (ps.main) mains++;
        if (mains > 1) throw new CompileError(prog.procs.get(0).line, "more than one procedure has OPTIONS(MAIN)");
        if (mains == 0 && separate) {
            // an external procedure (or several) to be linked with a MAIN procedure elsewhere
        } else if (mains == 0) {
            if (prog.procs.size() == 1) {
                prog.procs.get(0).main = true;
                warnings.add("line " + prog.procs.get(0).line + ": no OPTIONS(MAIN); treating " + prog.procs.get(0).name
                        + " as the main procedure");
            } else {
                throw new CompileError(prog.procs.get(0).line, "no procedure has OPTIONS(MAIN)");
            }
        }
        for (ProcStmt ps : prog.procs) findFetches(ps);
        for (ProcStmt ps : prog.procs) buildProc(ps, global, null);
        declareLikes();
        for (Proc p : new ArrayList<>(procs)) if (p.entryImpl == null) bindParams(p);
        for (Proc p : new ArrayList<>(procs)) {
            if (p.entryImpl != null) continue; // an entry point: its code is its procedure's
            procCheckScopes(p);
            resolveStmts(p.node.body, p.block, p);
        }
        checkScopes.clear();
        for (int i = 0; i < onUnits.size(); i++) {
            OnUnit u = onUnits.get(i);
            if (u.node.body != null) resolveStmts(List.of(u.node.body), unitBlocks.get(u), u);
        }
        computeCaptures();
        for (Var v : allVars) if (v.external && !v.fileConst)
            externVars.add(new String[] {v.qual, CodeGen.extSig(v), String.valueOf(v.line)});
        for (Proc p : procs) {
            if (p.parentProc != null || p.isMain || p.entries != null) continue;
            Export e = new Export();
            e.name = p.name;
            e.cls = sanitize(p.name);
            e.method = p.method;
            e.desc = p.descriptor();
            e.sig = linkSig(p.params, p.ret);
            e.pretty = pretty(p.params, p.ret);
            e.line = p.node.line;
            e.proc = p;
            exports.add(e);
        }
    }

    void computeCaptures() {
        // bounds/INITIAL of procedure-level variables (may add references and implicit variables)
        for (Proc p : procs) {
            if (p.entryImpl != null) continue;
            for (Var v : new ArrayList<>(p.block.vars)) resolveVarDecl(v, p.block, p);
        }
        for (Proc p : procs) p.captured.addAll(p.directFree);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Proc p : procs) {
                for (Proc q : p.callees) {
                    for (Var v : q.captured) {
                        if (v.owner != p && p.captured.add(v)) changed = true;
                    }
                }
            }
        }
        for (Proc p : procs) {
            if (p.parentProc == null && !p.captured.isEmpty())
                throw new CompileError(p.node.line, "internal: top-level procedure captures variables");
        }
        for (Object[] x : staticEntryInits) {
            Var v = (Var) x[0];
            Ref r = (Ref) x[1];
            if (!r.proc.captured.isEmpty()) {
                Var c = r.proc.captured.iterator().next();
                throw new CompileError(r.line, "STATIC " + v.qual + " cannot have INITIAL(" + r.proc.name + "): " + r.proc.name
                        + " uses " + c.qual + " of an enclosing procedure, which does not exist yet when STATIC storage is"
                        + " set up; make " + v.root.qual + " AUTOMATIC, or assign the ENTRY value in a statement");
            }
        }
        for (OnUnit u : onUnits) {
            for (Proc q : u.callees) {
                if (!q.captured.isEmpty())
                    throw new CompileError(u.node.line, "ON-unit calls " + q.name + ", which uses local variables of an"
                            + " enclosing procedure; this is not supported");
            }
        }
    }
}
