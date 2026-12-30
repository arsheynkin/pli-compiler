package pli.compiler;

import java.util.ArrayList;
import java.util.List;

/** Syntax tree. Fields marked "resolved" are filled in by the Resolver. */
final class Ast {
    private Ast() {}

    abstract static class Node {
        int line;
    }

    // ============================================================== expressions

    abstract static class Expr extends Node {
        Type type; // resolved
    }

    static final class NumLit extends Expr {
        final String text;

        NumLit(String text) { this.text = text; }
    }

    static final class StrLit extends Expr {
        final String value;
        final boolean bit;
        /** 'text'W or 'text'G: a WIDECHAR (GRAPHIC) constant */
        boolean wide;
        /** 'text'U or 'C384'UX: UCHAR */
        boolean uchar;

        StrLit(String value, boolean bit) {
            this.value = value;
            this.bit = bit;
        }
    }

    enum RefKind { SCALAR, ELEMENT, ARRAY, STRUCT, CALL, BUILTIN, ENTRYVAL, LABEL }

    static final class Ref extends Expr {
        final List<String> names; // qualified name parts, e.g. EMP.NAME
        List<Expr> args;          // null when no parenthesised list follows
        Expr qualifier;           // pointer in P->X (or the BASED variable's default pointer, once resolved)
        /** PUT DATA of a member of a UNION (rewritten to PLI$UNION): the member's name */
        String dataName;
        /** a call of an OPTIONS(JAVA) entry: the Java method chosen for it */
        /** OPTIONS(JAVA): the Java method, constructor (EXT '...new') or static field (no arguments) called */
        java.lang.reflect.Member jmethod;
        String jowner;      // the class named in the instruction (internal name)
        /** for each argument given to Java as a callback: how its procedure's arguments are made (pli.runtime.Callback) */
        String[] jsigs;
        boolean defaultQual;      // qualifier was taken from the BASED(...) declaration
        /** a BASED CHAR(n) or BIT(n) with n an expression: n, resolved for this reference */
        Expr viewLen;
        boolean parenthesized;    // written (X): passed to a procedure as a dummy argument
        boolean viaHandle;        // H=>X: qualifier is a HANDLE
        /** a call of a procedure whose last parameter is LIST: the arguments after the parameters */
        List<Expr> vargs;
        /** the arguments after a LIST parameter are passed by address (VARGLIST points to their addresses) */
        boolean vargsByAddr;
        // resolved
        RefKind kind;
        Symbols.Var var;
        Symbols.Proc proc;  // CALL: the procedure, or the signature of an ENTRY variable (then var is set)
        String builtin;
        /** call of an unchecked ENTRY: the arguments as passed, as parameters (type and dims) */
        List<Symbols.Var> argParams;
        /** NEW(:t:), FIRST(:t:), LAST(:t:): the type named */
        String typeArg;
        /** a built-in's resolved helper data (e.g. the structure of NEW, an ordinal constant's value) */
        Object extra;
        /** E(I)(X): the argument list that follows the subscripts of an element of an array of ENTRY variables */
        List<Expr> args2;
        /** resolved call of an element of an array of ENTRY variables: the element */
        Ref entryElem;
        /** resolved: a temporary array holding the value of an array expression; fill computes it, just before the use */
        Stmt arrFill;
        /** resolved: a cross section passed to a parameter: the assignment that copies the parameter back after the call */
        Stmt arrPost;

        Ref(List<String> names, List<Expr> args) {
            this.names = names;
            this.args = args;
        }

        String fullName() { return String.join(".", names); }
    }

    /** '*' as a subscript: a cross section of an array, A(*, 2) */
    static final class Star extends Expr {}

    static final class Unary extends Expr {
        final String op;
        final Expr e;

        Unary(String op, Expr e) {
            this.op = op;
            this.e = e;
        }
    }

    static final class Binary extends Expr {
        final String op;
        final Expr l, r;
        Type operandType; // resolved: common type operands are converted to
        /** resolved, for & | ^ with an operand that is not a bit string: the bit string each operand becomes */
        Type lBits, rBits;
        /** made by the compiler (a DO loop's step): ORDINAL operands are taken as their values */
        boolean internal;

        Binary(String op, Expr l, Expr r) {
            this.op = op;
            this.l = l;
            this.r = r;
        }
    }

    /** A compiler temporary held in a JVM local; created by the Resolver. */
    static final class Temp extends Expr {
        int slot = -1; // assigned by the code generator

        Temp(Type t) { this.type = t; }
    }

    // =============================================================== statements

    abstract static class Stmt extends Node {
        List<String> labels = new ArrayList<>();
        /** condition prefix CHECK(names) (empty list: CHECK of every variable); null if none */
        List<String> checkNames;
        /** condition prefix NOCHECK */
        boolean noCheck;
        /** condition prefixes other than CHECK: SIZE, NOZERODIVIDE, ... (normalized names); null if none */
        List<String> condPrefixes;
        /** the conditions disabled for this statement (Conds bits), set before code generation; -1: as the statement containing it */
        int condMask = -1;
    }

    static final class Attrs implements Cloneable {
        String scale;       // FIXED / FLOAT
        String base;        // BINARY / DECIMAL
        Integer prec, frac;
        boolean isChar, isBit, varying, starLen, complex;
        Integer strLen;
        Expr strLenExpr;    // CHAR(expr REFER(name))
        Ref strLenRefer;
        boolean isStatic, builtin, entry, isLabel, external;
        /** DECLARE name CONDITION: a programmer-named condition (no storage) */
        boolean condition;
        /** UNSIGNED (FIXED BINARY) */
        boolean unsigned;
        /** JSONNAME('name'): the name used for the item in JSON text */
        String jsonName;
        /** JSONOMIT: the JSONPUT functions leave the item out when it is the null string or 0 */
        boolean jsonOmit;
        /** XMLNAME('name'), and XMLOMIT, XMLATTR, XMLCONTENT (bits): for XMLCHAR */
        String xmlName;
        int xmlFlags;
        static final int XML_OMIT = 1, XML_ATTR = 2, XML_CONTENT = 4;
        /** OPTIONAL: a parameter whose argument may be omitted (* or left off the end) */
        boolean optional;
        /** DIMACROSS [(bounds)]: the structure's dimensions are its members' (dims: given here) */
        boolean dimacross;
        List<Bound> dimacrossBounds;
        /** LIST: the last parameter; more arguments may follow it (VARGLIST) */
        boolean list;
        /** OFFSET(area) LOCATES(attributes): the area, the attributes, and the hidden BASED variable of them */
        Expr offsetArea;
        boolean isOffset;
        Attrs locates;
        String locatesName;
        /** VALUELIST(...) and VALUERANGE(lo, hi): the values VALIDVALUE accepts */
        List<Expr> valueList;
        Expr rangeLo, rangeHi;
        boolean controlled, based, isPtr, isEvent, isTask, isArea;
        Expr basedPtr;      // BASED(p): the default pointer
        Integer areaSize;   // AREA(n); -1 for AREA(*)
        Attrs returns;      // for ENTRY RETURNS(...)
        boolean isFile, variable, internal;
        String fileAttrs = ""; // STREAM RECORD INPUT OUTPUT UPDATE PRINT SEQUENTIAL DIRECT KEYED
        String env;         // ENVIRONMENT(...) contents
        List<ParamDesc> entryParams; // ENTRY(...) parameter descriptors; null: none given
        String extName;     // EXTERNAL('name')
        String extNameRaw;  // the same, as written (case kept): a Java name for OPTIONS(JAVA)
        /** OPTIONS(JAVA): the ENTRY is a public static method of a Java class */
        boolean javaOpt;
        /** OPTIONS(BYVALUE) of an ENTRY */
        boolean byValueOpt;
        String pic;         // PICTURE 'spec' (normalized)
        Ref like;           // LIKE structure
        String typeName;    // TYPE t: a DEFINE STRUCTURE, ALIAS or ORDINAL
        String ordType;     // ORDINAL t
        String handleType;  // HANDLE t
        String javaType;    // HANDLE JAVA('class'): a Java object (the class name as written)
        boolean union;      // UNION (CELL): the members overlay each other
        int align;          // 1: ALIGNED, 2: UNALIGNED, 0: the default
        int strFlags;       // Type.WIDE / GRAPHIC / VARZ
        boolean noLen;      // CHARACTER / BIT without a length (1 by default)
        List<GenericAlt> generic; // GENERIC (...)
        Ref defined;        // DEFINED base
        Expr position;      // POSITION(n)
        List<InitItem> init;
        int line;

        /** resolved ORDINAL type */
        Type.Ordinal ordinal;

        Attrs copy() {
            try {
                return (Attrs) clone();
            } catch (CloneNotSupportedException e) {
                throw new IllegalStateException(e);
            }
        }

        boolean any() {
            return scale != null || base != null || isChar || isBit || isPtr || isEvent || isTask || isArea || isFile || pic != null || complex || isLabel
                    || ordinal != null || ordType != null || javaType != null;
        }
    }

    /** a parameter descriptor of an ENTRY declaration; attrs == null when it is empty (no conversion) */
    static final class ParamDesc {
        List<Bound> dims;
        Attrs attrs;
        int line;
        /** a structure descriptor ENTRY(1, 2 FIXED, 2 CHAR(5)): the structure, as a declaration */
        DeclItem struct;
        /** '*' in a GENERIC descriptor: any argument; '*' or nothing in an ENTRY: no descriptor for the parameter */
        boolean any;
    }

    /** an alternative of a GENERIC declaration: entry WHEN (descriptors), or entry OTHERWISE */
    static final class GenericAlt {
        String entry;
        List<ParamDesc> descs = new ArrayList<>();
        boolean otherwise;
        int line;
    }

    static final class Bound {
        Expr lo, hi;   // lo may be null (defaults to 1)
        boolean star;
        Ref refer;     // hi REFER(name): the bound is stored in member name at ALLOCATE
    }

    static final class InitItem {
        Expr repeat;   // null = 1
        boolean starRepeat;
        Expr value;
        List<InitItem> group; // for (n)(a,b,c)
    }

    static final class DeclItem {
        int level;
        String name;
        /** the name as it was written, for JSON(CASE(ASIS)) */
        String rawName;
        List<Bound> dims;
        Attrs attrs = new Attrs();
        int line;
        List<DeclItem> members = new ArrayList<>();
    }

    static final class DeclStmt extends Stmt {
        final List<DeclItem> items = new ArrayList<>();
    }

    static final class ProcStmt extends Stmt {
        String name;
        List<String> params = new ArrayList<>();
        boolean main, recursive;
        /** OPTIONS(BYVALUE): the arguments after a LIST parameter are passed as values, not addresses */
        boolean byValue;
        Attrs returns;
        List<Stmt> body = new ArrayList<>();
        Symbols.Proc sym; // resolved
        int endLine;
    }

    static final class AssignStmt extends Stmt {
        final List<Expr> targets;
        Expr value;
        Temp temp; // resolved: for multiple targets
        /** resolved: a structure assignment, as the assignments of its members */
        List<Stmt> expanded;
        /** resolved: CHECK of a target: for each, its condition name and the PUT DATA that shows its new value */
        List<String> checkConds;
        List<PutStmt> checks;
        /** , BY NAME */
        boolean byName;
        /** , BY DIMACROSS(e): the subscript of the DIMACROSS operands */
        Expr byDimacross;

        AssignStmt(List<Expr> targets, Expr value) {
            this.targets = targets;
            this.value = value;
        }
    }

    static final class IfStmt extends Stmt {
        Expr cond;
        Stmt then, otherwise;
    }

    /** DO group or loop. */
    static final class DoStmt extends Stmt {
        boolean iterative;
        Ref var;
        Expr from, to, by;
        boolean thru;                                 // UPTHRU / DOWNTHRU
        Expr whileE, untilE;
        Expr repeat;                                  // REPEAT expr: the next value of the control variable
        List<DoStmt> more = new ArrayList<>();        // DO I = 1, 3, 5 TO 9: the specifications after the first
        boolean once;                                 // resolved: no TO, BY or REPEAT: the body runs once
        List<Stmt> body = new ArrayList<>();
        // resolved helpers for controlled loops
        Temp toTemp, byTemp;
        Expr testUp, testDown, increment, byNonNeg;
        Expr thruEnd;   // resolved UPTHRU / DOWNTHRU: the control variable has reached the end value
        Integer bySign; // known sign of BY when it is a constant
    }

    static final class When {
        List<Expr> values = new ArrayList<>();
        List<Expr> conds; // resolved
        Stmt body;
        int line;
    }

    static final class SelectStmt extends Stmt {
        Expr subject;
        Temp subjectTemp;
        List<When> whens = new ArrayList<>();
        Stmt otherwise;
        boolean hasOtherwise;
    }

    static final class BeginStmt extends Stmt {
        List<Stmt> body = new ArrayList<>();
        Symbols.Block block; // resolved
    }

    static final class CallStmt extends Stmt {
        Ref target;
        boolean task;            // CALL ... TASK / EVENT / PRIORITY, or ATTACH
        Expr taskVar, eventVar, priority;
        /** resolved: LOCNEWSPACE and LOCNEWVALUE, as the statements they stand for */
        List<Stmt> replacement;
    }

    /** One item of an ALLOCATE statement. */
    static final class AllocItem {
        Ref target;
        List<Bound> dims;   // ALLOCATE A(n): bounds that replace the declared ones
        Expr charLen;       // ALLOCATE S CHAR(n), for a CHAR(*) variable
        List<InitItem> init; // ALLOCATE A INITIAL(...): replaces the declared INITIAL
        Expr in;
        Ref set;
        int line;
        // resolved
        Symbols.Var var;    // level-1 variable (or structure)
        Temp temp;          // holds a new based allocation
    }

    static final class AllocateStmt extends Stmt {
        final List<AllocItem> items = new ArrayList<>();
    }

    static final class FreeItem {
        Ref target;
        Expr in;
        int line;
        Symbols.Var var; // resolved: level-1 variable (or structure)
    }

    static final class FreeStmt extends Stmt {
        final List<FreeItem> items = new ArrayList<>();
    }

    /** WAIT (e, ...) (n);  or  WAIT THREAD(t); */
    static final class WaitStmt extends Stmt {
        final List<Expr> events = new ArrayList<>();
        Expr count, thread;
    }

    static final class DelayStmt extends Stmt {
        Expr millis;
    }

    static final class ReturnStmt extends Stmt {
        Expr value;
    }

    static final class GotoStmt extends Stmt {
        String target;
        /** GO TO a LABEL variable, or an element of a subscripted label: the label value; null for a label constant */
        Expr targetExpr;
        Symbols.LabelInfo info; // resolved
        boolean nonLocal;
    }

    static final class LeaveStmt extends Stmt {
        String target;
        final boolean iterate;

        LeaveStmt(boolean iterate) { this.iterate = iterate; }
    }

    static final class StopStmt extends Stmt {}

    /** name: ENTRY [(parameters)] [RETURNS(...)]; a secondary entry point of the procedure containing it */
    static final class EntryStmt extends Stmt {
        String name;
        List<String> params = new ArrayList<>();
        Attrs returns;
        Symbols.Proc sym; // resolved
    }

    /** label: FORMAT (format list); used by R(label) in GET / PUT EDIT */
    static final class FormatStmt extends Stmt {
        List<String> codes = new ArrayList<>();
    }

    /** a RANGE of DEFAULT: names from letter to letter, names that start with a prefix, or every name (*) */
    static final class DefaultRange {
        String from, to;    // RANGE(A:F)
        String prefix;      // RANGE(XYZ)
        boolean all;        // RANGE(*)
    }

    /** DEFAULT RANGE(...) attributes [VALUE(...)], ... */
    static final class DefaultRule {
        List<DefaultRange> ranges = new ArrayList<>();
        Attrs attrs = new Attrs();
        List<Attrs> values = new ArrayList<>();
        boolean descriptors;
        int line;
    }

    static final class DefaultStmt extends Stmt {
        List<DefaultRule> rules = new ArrayList<>();
    }

    /** DEFINE STRUCTURE / ALIAS / ORDINAL */
    static final class DefineStmt extends Stmt {
        String what;            // STRUCTURE, ALIAS or ORDINAL
        String name;
        DeclItem struct;        // STRUCTURE
        Attrs attrs;            // ALIAS
        List<String> members = new ArrayList<>();  // ORDINAL
        List<Expr> values = new ArrayList<>();     // ORDINAL: VALUE(n) of each member, or null
        Integer prec;
        boolean signed;
    }

    /** FETCH name [TITLE(t)], ...;  RELEASE name, ...; */
    static final class FetchStmt extends Stmt {
        boolean release;
        List<String> names = new ArrayList<>();
        List<Expr> titles = new ArrayList<>();
        List<Symbols.Proc> entries = new ArrayList<>(); // resolved
    }

    static final class NullStmt extends Stmt {}

    /** ASSERT TRUE(x) | FALSE(x) | COMPARE(actual, expected [, op]) | UNREACHABLE [TEXT(t)] */
    static final class AssertStmt extends Stmt {
        String kind;
        Expr test, actual, expected, text;
        /** COMPARE: EQ, NE, LT, LE, GT or GE */
        String op = "EQ";
        /** COMPARE: actual op expected, resolved */
        Binary cmp;
        /** for ONPACKAGE */
        String pkg = "";
    }

    static final class SignalStmt extends Stmt {
        String condition;
        Expr file;          // ENDFILE(f) etc.
    }

    /** An item of a PUT/GET data list; either an expression or a repetitive group. */
    static final class DataItem {
        Expr expr;
        List<DataItem> group;
        DoStmt loop;
        int line;
    }

    static final class EditPart {
        List<DataItem> items;
        String formats; // run-time format code string
        /** expressions in the formats, written #0, #1, ... in the codes: F(LENGTH(S)), (N) A */
        List<Expr> fexprs = new ArrayList<>();
    }

    static final class PutStmt extends Stmt {
        Expr file;          // FILE(f); null: SYSPRINT (unless string)
        Ref string;         // PUT STRING(s)
        Expr lineNo;        // LINE(n)
        Temp fileTemp;      // resolved
        Expr skip;          // null: none
        boolean hasSkip, page;
        String mode;        // LIST, EDIT, DATA or null
        List<DataItem> items = new ArrayList<>();
        List<EditPart> edit = new ArrayList<>();
        List<Ref> dataTargets;  // resolved PUT DATA: each scalar, element or array
    }

    static final class GetStmt extends Stmt {
        Expr file;          // FILE(f); null: SYSIN (unless string)
        Expr string;        // GET STRING(s)
        boolean skip;
        Expr skipCount;
        String mode;        // LIST, EDIT or null
        List<DataItem> items = new ArrayList<>();
        List<EditPart> edit = new ArrayList<>();
        Temp temp;          // resolved: receives each token
        Temp fileTemp;      // resolved
        List<Ref> dataTargets;  // resolved GET DATA: each scalar or array that may be named in the input
        Temp dataTemp;      // resolved GET DATA: the items read
        List<String> checkConds; // resolved CHECK: as for an assignment
        List<PutStmt> checks;
        /** COPY [(file)]: the input read is written to file (SYSPRINT if null) */
        boolean copy;
        Expr copyFile;
    }

    static final class OpenItem {
        Expr file;
        String opts = "";
        Expr title, linesize, pagesize;
        int line;
    }

    static final class OpenStmt extends Stmt {
        final List<OpenItem> items = new ArrayList<>();
    }

    static final class CloseStmt extends Stmt {
        final List<Expr> files = new ArrayList<>();
    }

    /** READ, WRITE, REWRITE, DELETE and LOCATE */
    static final class RecordStmt extends Stmt {
        final String verb;
        Expr file;
        Ref data;           // INTO(x) / FROM(x); LOCATE x
        Ref set;            // SET(p): READ ... SET(p), LOCATE ... SET(p)
        Symbols.Var setVar; // resolved READ SET: the BASED variable that describes the record
        Temp temp;          // resolved READ SET / LOCATE: the new allocation
        List<Stmt> expanded; // resolved READ SET / LOCATE: ALLOCATE, then READ INTO / LOCATE of the allocation
        Expr key;           // KEY(k) / KEYFROM(k)
        Ref keyTo;          // KEYTO(v)
        Expr ignore;        // READ ... IGNORE(n)
        Ref event;          // EVENT(e): asynchronous; its conditions are raised by WAIT(e)
        String layout;      // resolved: record layout of data
        List<Symbols.Var> leaves; // resolved: the elementary items of data, in order

        RecordStmt(String verb) { this.verb = verb; }
    }

    static final class DisplayStmt extends Stmt {
        Expr value;
        Ref reply;
    }

    static final class OnStmt extends Stmt {
        String condition;
        Expr file;          // ENDFILE(f) etc.
        Stmt body;          // null for SYSTEM
        boolean system;
        /** REVERT: the ON-unit in effect when the block was entered comes back */
        boolean revert;
        Symbols.OnUnit unit; // resolved
    }

    static final class Program {
        List<ProcStmt> procs = new ArrayList<>();
        /** the name of the PACKAGE statement, if there is one */
        String packageName;
        /** warnings from parsing */
        List<String> warnings = new ArrayList<>();
    }
}
