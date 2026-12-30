package pli.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Symbol-table structures shared by the Resolver and the code generator. */
final class Symbols {
    private Symbols() {}

    /** A PL/I block (procedure or BEGIN) holding declarations. */
    static final class Block {
        final Block parent;
        final Map<String, List<Var>> byName = new HashMap<>();
        final Map<String, Proc> procs = new HashMap<>();
        final Set<String> builtins = new java.util.HashSet<>();
        final List<Var> vars = new ArrayList<>();
        /** DEFINE STRUCTURE (its hidden BASED structure, a Var), DEFINE ALIAS (Attrs), DEFINE ORDINAL (Type.Ordinal) */
        final Map<String, Object> types = new HashMap<>();
        /** the members of the ORDINALs defined here */
        final Map<String, Type.Ordinal> ordConsts = new HashMap<>();
        /** FORMAT statements, by label */
        final Map<String, Ast.FormatStmt> formats = new HashMap<>();
        /** GENERIC declarations */
        final Map<String, List<Ast.GenericAlt>> generics = new HashMap<>();
        /** DEFAULT rules, in order */
        final List<Ast.DefaultRule> defaults = new ArrayList<>();
        /** ON or REVERT statements are among its own (a BEGIN block: it keeps the ON-units it was entered with) */
        boolean setsUnits;

        Block(Block parent) {
            this.parent = parent;
        }

        void add(Var v) {
            vars.add(v);
            byName.computeIfAbsent(v.name, k -> new ArrayList<>()).add(v);
        }
    }

    /** A JVM method context: a procedure or an ON-unit. Labels live here. */
    abstract static class Ctx {
        final Map<String, LabelInfo> labels = new LinkedHashMap<>();
        /** subscripted labels L(1):, L(2): ... by name, then subscript */
        final Map<String, java.util.TreeMap<Long, LabelInfo>> labelArrays = new HashMap<>();
        Ctx lexParent;
        String method;
        boolean needsGotoHandler;
        /** it has ON or REVERT statements: the ON-units it establishes end when it does */
        boolean setsUnits;

        abstract Proc proc(); // the procedure whose variables this context sees as its own
    }

    static final class LabelInfo {
        final String name;
        final int id;
        final Ctx ctx;
        boolean nonLocalTarget;
        /** used as a value (assigned to a LABEL variable, passed, ...): GO TO through a variable can reach it */
        boolean valueUsed;

        LabelInfo(String name, int id, Ctx ctx) {
            this.name = name;
            this.id = id;
            this.ctx = ctx;
        }
    }

    static final class Var {
        String name;     // simple name
        String qual;     // fully qualified (structure members: A.B.C)
        /** the name as written, JSONNAME and JSONOMIT: for the JSON built-ins */
        String rawName, jsonName, xmlName;
        boolean jsonOmit;
        /** OPTIONAL parameter: its argument may be omitted, and then its storage is null */
        boolean optional;
        /** a parameter of an ENTRY declaration whose descriptor is '*' or empty: its argument is passed as it is */
        boolean noDesc;
        /** DIMACROSS (a structure); LIST (the last parameter); OFFSET LOCATES: the hidden BASED variable, the area */
        boolean dimacross, list;
        String locatesName;
        Ast.Expr offsetArea;
        /** VALUELIST and VALUERANGE (for VALIDVALUE) */
        List<Ast.Expr> valueList;
        Ast.Expr rangeLo, rangeHi;
        Type type;
        List<Ast.Bound> dims; // null for scalars
        List<Ast.InitItem> init;
        boolean param, isStatic, isField, structure, implicit;
        /** CONTROLLED: storage is a pli.runtime.Ctl in a static field */
        boolean controlled;
        /** BASED: no storage of its own; reached through a pointer */
        boolean based;
        /** BASED(p) of the level-1 variable; null if none */
        Ast.Expr basedPtr;
        /** level-1 variable or structure this item belongs to (itself for a level-1 scalar/array) */
        Var root;
        /** for a level-1 item: its elementary items, in order (for a scalar/array: itself) */
        List<Var> leaves;
        /** position among the root's leaves: member index in a based allocation */
        int recIndex;
        /** block containing the declaration */
        Block declBlock;
        /** a file constant: a static field holding the pli.runtime.PFile */
        boolean fileConst;
        /** EXTERNAL: shared by name with the other compilation units */
        boolean external;
        String fileAttrs, env;
        /** CHAR(expr REFER(n)) in a BASED structure: the length, evaluated at ALLOCATE, and the member n */
        Ast.Expr lenExpr;
        /** CHAR(expr) of an AUTOMATIC variable: its length, computed when the block is entered */
        Ast.Expr autoLen;
        Var lenRefer;
        /** for each dimension: the member its upper bound is stored in by ALLOCATE (REFER), or null */
        List<Var> boundRefers;

        /** a structure: its declaration (copied by LIKE) */
        Ast.DeclItem decl;
        /** a structure: ALIGNED (1) or UNALIGNED (2) as its containing structures give it; 0 if they do not */
        int alignInh;

        /** a member of a UNION: the hidden BIT string holding the union, the member's bit offset in it, and its bits */
        Var unionBits;
        long unionOff;
        int unionSize;
        /** a structure parameter: the hidden POINTER parameter its members are located by */
        Var structPtr;
        /** a POINTER parameter standing for a structure: the structure's elementary items (for checking arguments) */
        List<Var> structLeaves;
        /** a structure parameter: the structure */
        Var structOf;
        /** CHECK prefix applies to it */
        boolean checked;
        /** a compiler temporary array for the value of an array expression: made where it is used, not at block entry */
        boolean arrTemp;

        /** DEFINED: the base reference (and POSITION) this item overlays; it has no storage of its own */
        Ast.Ref definedBase;
        Ast.Expr position;

        /** a DEFINED item, or a member of a DEFINED structure */
        boolean isDefined() { return definedBase != null || (root != null && root != this && root.definedBase != null) || unionBits != null; }

        /** ENTRY variable or parameter: its parameters and RETURNS */
        Proc sig;
        Ctx owner;
        int id;
        String javaName;
        int line;

        boolean isArray() { return dims != null; }

        /** descriptor of the storage: a cell or a PArr */
        String storageDesc() {
            if (controlled && param) return "Lpli/runtime/Ctl;"; // a CONTROLLED parameter: the argument's generations
            return isArray() ? "Lpli/runtime/PArr;" : type.cellDesc();
        }

        /** class of the storage, as used by checkcast / ldc */
        String storageClass() { return isArray() ? "pli/runtime/PArr" : type.cellDesc(); }

        /** descriptor of the static field holding the variable */
        String fieldDesc() { return controlled ? "Lpli/runtime/Ctl;" : storageDesc(); }
    }

    static final class Proc extends Ctx {
        Ast.ProcStmt node;  // null for an ENTRY declaration
        String name;
        /** declared ENTRY (EXTERNAL): defined in another compilation unit, or later in this one */
        boolean external;
        /** class holding the code; null: this compilation unit's class */
        String extClass;
        /** the ENTRY declaration gave parameter descriptors (false: arguments are passed as they are) */
        boolean checked = true;
        /** the signature of an ENTRY variable, not a procedure */
        boolean isSig;
        /** not declared: taken to be an external procedure because of CALL name */
        boolean implicit;
        int declLine;
        Proc parentProc;
        Block block;
        List<Var> params = new ArrayList<>();
        /** its last parameter is LIST and it uses VARGLIST: the arguments after it are kept */
        boolean usesVarglist;
        /** OPTIONS(BYVALUE): the arguments after a LIST parameter are passed as values (BYADDR, the default: their addresses) */
        boolean byValue;
        Type ret = Type.VOID;
        boolean isMain;
        /** FETCHed: loaded at run time, called through RT */
        boolean fetchable;
        /** OPTIONS(JAVA) EXTERNAL('pkg.Class.method'): the class and method name */
        String javaClass, javaMethod;
        /** an entry point (the procedure's own, or an ENTRY statement's) of a procedure with ENTRY statements: the procedure's code */
        Proc entryImpl;
        int entryIndex;
        /** a procedure with ENTRY statements: its entry points (index 0 is the procedure's own) */
        List<Proc> entries;
        /** for an entry point: the ENTRY statement (null for the procedure's own) */
        Ast.EntryStmt entryStmt;
        final Set<Var> directFree = new LinkedHashSet<>();
        final Set<Proc> callees = new LinkedHashSet<>();
        final LinkedHashSet<Var> captured = new LinkedHashSet<>();

        @Override
        Proc proc() { return this; }

        /** the JVM descriptor; for a call of an unchecked ENTRY, ps describe the arguments as passed */
        String descriptor() { return descriptor(params); }

        String descriptor(List<Var> ps) {
            StringBuilder sb = new StringBuilder("(");
            for (Var p : ps) sb.append(p.storageDesc());
            for (Var c : captured) sb.append(c.storageDesc());
            sb.append(')').append(ret.desc());
            return sb.toString();
        }
    }

    static final class OnUnit extends Ctx {
        int id;
        Ast.OnStmt node;
        final Set<Proc> callees = new LinkedHashSet<>();

        @Override
        Proc proc() { return lexParent.proc(); }
    }
}
