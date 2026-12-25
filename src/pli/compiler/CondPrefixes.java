package pli.compiler;

import pli.compiler.Ast.*;
import pli.runtime.Conds;

import java.util.ArrayList;
import java.util.List;

/**
 * Condition prefixes such as (NOZERODIVIDE, SIZE): give each statement the set of conditions
 * disabled for it (Stmt.condMask): its own prefixes over those of the statements, blocks and
 * procedures containing it. An ON-unit has the prefixes in force at its ON statement.
 */
final class CondPrefixes {
    private CondPrefixes() {}

    private static final class Mark {
        final int line, mask;

        Mark(int line, int mask) {
            this.line = line;
            this.mask = mask;
        }
    }

    /** the masks of a program's statements; returns the table of lines where they change, or null if no prefix is used */
    static String assign(Program prog) {
        List<Mark> marks = new ArrayList<>();
        boolean[] used = {false};
        for (ProcStmt p : prog.procs) visit(p, Conds.DEFAULT, marks, used);
        if (!used[0]) return null;
        marks.sort((a, b) -> Integer.compare(a.line, b.line));
        StringBuilder sb = new StringBuilder();
        int last = Conds.DEFAULT;
        int lastLine = -1;
        for (Mark m : marks) {
            if (m.line == lastLine) continue; // the first statement on a line decides it
            lastLine = m.line;
            if (m.mask == last) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(m.line).append(':').append(m.mask);
            last = m.mask;
        }
        return sb.toString();
    }

    static int apply(List<String> prefixes, int mask) {
        for (String c : prefixes) {
            boolean no = c.startsWith("NO") && Conds.bit(c) == 0;
            String base = no ? c.substring(2) : c;
            int b = Conds.bit(base);
            if (b == 0) continue;
            if (no) {
                mask |= b;
                if (b == Conds.SIZE) mask |= Conds.NOSIZE_GIVEN;
            } else {
                mask &= ~b;
                if (b == Conds.SIZE) mask &= ~Conds.NOSIZE_GIVEN;
            }
        }
        return mask;
    }

    private static void visit(Stmt s, int mask, List<Mark> marks, boolean[] used) {
        if (s == null) return;
        if (s.condPrefixes != null) {
            used[0] = true;
            mask = apply(s.condPrefixes, mask);
        }
        s.condMask = mask;
        marks.add(new Mark(s.line, mask));
        if (s instanceof ProcStmt) {
            for (Stmt x : ((ProcStmt) s).body) visit(x, mask, marks, used);
        } else if (s instanceof IfStmt) {
            visit(((IfStmt) s).then, mask, marks, used);
            visit(((IfStmt) s).otherwise, mask, marks, used);
        } else if (s instanceof DoStmt) {
            for (Stmt x : ((DoStmt) s).body) visit(x, mask, marks, used);
        } else if (s instanceof BeginStmt) {
            for (Stmt x : ((BeginStmt) s).body) visit(x, mask, marks, used);
        } else if (s instanceof SelectStmt) {
            for (When w : ((SelectStmt) s).whens) visit(w.body, mask, marks, used);
            visit(((SelectStmt) s).otherwise, mask, marks, used);
        } else if (s instanceof OnStmt) {
            visit(((OnStmt) s).body, mask, marks, used);
        }
    }
}
