package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.Block;
import pli.compiler.Symbols.Ctx;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The supported built-in functions: argument checking and result types. */
final class Builtins {
    private Builtins() {}

    /** name -> {min args, max args} */
    private static final Map<String, int[]> ARITY = new HashMap<>();
    /** the built-ins done by one RTX method (see Simple) */
    private static final Map<String, Simple> SIMPLE = new HashMap<>();

    private static void def(int min, int max, String... names) {
        for (String n : names) ARITY.put(n, new int[] {min, max});
    }

    static {
        def(1, 1, "ABS", "SIGN", "SQRT", "SIN", "COS", "TAN", "ASIN", "ACOS", "SINH", "COSH", "TANH", "EXP",
                "LOG", "LOG2", "LOG10", "FLOOR", "CEIL", "TRUNC", "LENGTH", "LTRIM", "RTRIM",
                "UPPERCASE", "LOWERCASE", "REVERSE", "SUM", "PROD", "ATANH", "MAXLENGTH", "CHARVAL");
        // TRIM(x, left, right): the characters to trim from each end
        def(1, 3, "TRIM");
        def(1, 1, "GETENV", "PUTENV");
        def(2, 3, "INDEXR");
        def(1, 2, "ATAN", "ROUND", "FLOAT", "CHAR", "CHARACTER", "BIT", "HBOUND", "LBOUND", "DIM");
        def(1, 3, "FIXED", "BINARY", "BIN", "DECIMAL", "DEC");
        def(2, 3, "INDEX", "VERIFY");
        def(2, 2, "MOD", "REM", "REPEAT", "COPY");
        // with an optional padding character
        def(2, 3, "LEFT", "RIGHT", "CENTER", "CENTRE", "CENTERLEFT", "CENTRELEFT", "CENTERRIGHT", "CENTRERIGHT");
        def(2, 3, "SUBSTR");
        def(3, 3, "TRANSLATE");
        def(3, 4, "DIVIDE");
        def(2, 64, "MAX", "MIN");
        def(0, 0, "DATE", "TIME");
        def(0, 1, "DATETIME");
        // dates as Lilian day numbers (1 = 15 October 1582) and seconds
        def(0, 3, "DAYS", "SECS");
        def(1, 2, "DAYSTODATE", "SECSTODATE");
        def(0, 1, "WEEKDAY");
        // integer bit operations (IBM extensions)
        def(2, 64, "IAND", "IOR", "IEOR");
        def(1, 1, "INOT", "ASCII", "HUGE", "TINY", "EPSILON");
        def(2, 2, "ISLL", "ISRL", "ISRA");
        def(0, 0, "PROCEDURENAME", "PROCNAME");
        def(1, 1, "GAMMA", "LOGGAMMA", "ERF", "ERFC");
        // trigonometry in degrees
        def(1, 1, "SIND", "COSD", "TAND");
        def(1, 2, "ATAND");
        // the command line, for the parameter of the MAIN procedure (see Resolver.bindParams)
        def(0, 0, "PLIMAINPARM$");
        def(0, 1, "RANDOM");
        // storage management
        def(1, 1, "ADDR", "ALLOCATION", "ALLOCN");
        // complex numbers
        def(1, 1, "REAL", "IMAG", "CONJG");
        def(2, 2, "CPLX", "COMPLEX");
        def(0, 0, "NULL", "SYSNULL", "EMPTY");
        def(1, 2, "POINTER", "PTR", "OFFSET");
        // tasking
        def(1, 1, "COMPLETION", "CPLN", "STATUS");
        def(0, 1, "PRIORITY");
        // input / output
        def(0, 0, "ONFILE", "ONKEY", "DATAFIELD");
        def(1, 1, "LINENO", "PAGENO", "COUNT");
        // condition information and return codes
        def(0, 0, "ONCODE", "ONCHAR", "ONSOURCE", "ONLOC", "PLIRETV", "COLLATE");
        def(1, 1, "PLIRETC", "PLIFREE");
        // internal representation, strings and arrays
        def(1, 1, "UNSPEC", "STRING", "ALL", "ANY", "HIGH", "LOW", "RANK", "BYTE", "STORAGE", "STG", "SIZE",
                "CURRENTSTORAGE", "CSTG", "BINARYVALUE", "BINVALUE", "POINTERVALUE", "PTRVALUE",
                "ORDINALNAME", "ORDINALPRED", "ORDINALSUCC", "WIDECHAR", "WCHAR", "WCHARVAL");
        def(1, 2, "HEX", "GRAPHIC");
        def(2, 2, "TALLY", "POLY", "POINTERADD", "PTRADD", "POINTERSUBTRACT", "PTRSUBTRACT", "POINTERDIFF", "PTRDIFF");
        def(2, 3, "SEARCH", "SEARCHR", "PRECISION");
        def(3, 3, "BOOL");
        def(3, 4, "ADD", "MULTIPLY");
        // more IBM built-ins
        def(2, 3, "SCRUBOUT", "SUBTO");
        def(3, 3, "REPLACEBY2");
        def(1, 3, "VALIDDATE");
        def(2, 4, "REPATTERN");
        def(1, 2, "Y4DATE", "Y4YEAR", "Y4JULIAN", "UTF8");
        def(1, 1, "DAYSTOSECS", "SECSTODAYS", "SQRTF", "LOCATION", "LOC", "BITLOCATION", "BITLOC", "UNALLOCATED",
                "SAMEKEY", "CURRENTSIZE");
        def(0, 0, "ONCOUNT", "ONSUBCODE", "ONWCHAR", "ONWSOURCE");
        def(1, 1, "OMITTED", "PRESENT");
        def(2, 2, "RAISE2", "LOWER2");
        def(2, 3, "HEXIMAGE");
        def(3, 3, "COMPARE", "PLIMOVE", "PLIOVER", "PLIFILL");
        def(0, 2, "PLIDUMP");
        // JSON text in a buffer (pointer, bytes): IBM's JSON built-ins
        def(2, 2, "JSONGETARRAYEND", "JSONGETARRAYSTART", "JSONGETCOLON", "JSONGETCOMMA", "JSONGETOBJECTEND",
                "JSONGETOBJECTSTART", "JSONPUTARRAYEND", "JSONPUTARRAYSTART", "JSONPUTCOLON", "JSONPUTCOMMA",
                "JSONPUTOBJECTEND", "JSONPUTOBJECTSTART", "JSONVALID");
        def(2, 3, "JSONGETMEMBER", "JSONGETVALUE");
        def(3, 4, "JSONPUTMEMBER", "JSONPUTVALUE");
        // XML: a structure written as XML into a buffer, and text escaped for XML
        def(3, 3, "XMLCHAR");
        def(4, 4, "XMLSCRUB");
        // SAX-style parsing: events go to the 24 ENTRY members of a structure
        def(4, 5, "PLISAXA");
        def(3, 4, "PLISAXB");
        // sorting (DFSORT): sort statement, record statement, storage, return code [, E15] [, E35] [, prefix, ...]
        def(4, 7, "PLISRTA");
        def(5, 8, "PLISRTB", "PLISRTC");
        def(6, 9, "PLISRTD");
        def(1, 1, "ADDRDATA");
        // handles and ordinals: NEW(:t:), FIRST(:t:), LAST(:t:)
        def(0, 0, "NEW", "FIRST", "LAST");

        // ---- built-ins done by one RTX method each (see Simple): the argument kinds, and the result
        // strings
        simple("VERIFYR", "verifyr", 2, "SSJ", 'J');
        simple("REPLACE", "replace", 3, "SSSJJ", 'S');
        simple("COLLAPSE", "collapse", 2, "SSJ", 'S');
        simple("SQUEEZE", "squeeze", 2, "SSJ", 'S');
        simple("UNHEX", "unhex", 1, "SS", 'S');
        simple("UPPERASCII", "upperAscii", 1, "S", 'S');
        simple("LOWERASCII", "lowerAscii", 1, "S", 'S');
        simple("UPPERLATIN1", "upperLatin1", 1, "S", 'S');
        simple("LOWERLATIN1", "lowerLatin1", 1, "S", 'S');
        simple("UUID", "uuid", 0, "", 'S').len = 36;
        simple("UUID4", "uuid4", 0, "", 'S').len = 36;
        simple("MAINNAME", "mainName", 0, "", 'S');
        simple("CODEPAGE", "codePage", 0, "", 'J');
        // buffers: target pointer and length, source pointer and length
        simple("BASE64ENCODE", "base64Encode", 4, "PJPJ", 'L');
        simple("BASE64DECODE", "base64Decode", 4, "PJPJ", 'L');
        simple("HEXDECODE", "hexDecode", 4, "PJPJ", 'L');
        // batch 6: UTF-8 and UTF-16 buffers, UCHAR
        simple("HEXDECODE8", "hexDecode8", 4, "PJPJ", 'L');
        simple("BASE64ENCODE8", "base64Encode8", 4, "PJPJ", 'L');
        simple("BASE64DECODE8", "base64Decode8", 4, "PJPJ", 'L');
        simple("BASE64ENCODE16", "base64Encode16", 4, "PJPJ", 'L');
        simple("BASE64DECODE16", "base64Decode16", 4, "PJPJ", 'L');
        simple("WSCOLLAPSE", "wsCollapse", 4, "PJPJ", 'L');
        simple("WSCOLLAPSE16", "wsCollapse16", 4, "PJPJ", 'L');
        simple("WSREPLACE", "wsReplace", 4, "PJPJ", 'L');
        simple("WSREPLACE16", "wsReplace16", 4, "PJPJ", 'L');
        simple("XMLSCRUB16", "xmlScrub16", 4, "PJPJ", 'L');
        def(4, 4, "WHITESPACECOLLAPSE", "WHITESPACEREPLACE", "XMLCLEAN");
        for (String k : new String[] {"12", "14", "21", "24", "41", "42"}) simple("MEMCU" + k, "memcu" + k, 4, "PJPJ", 'L');
        simple("MEMCONVERT", "memconvert", 6, "PJJPJJS", 'L');
        simple("BYTELENGTH", "bytelength", 1, "S", 'J');
        simple("UHIGH", "uhigh", 1, "J", 'Y');
        simple("ULOW", "ulow", 1, "J", 'Y');
        simple("WHIGH", "whigh", 1, "J", 'W');
        simple("WLOW", "wlow", 1, "J", 'W');
        simple("ONUCHAR", "onwchar", 0, "", 'Y');
        simple("ONUSOURCE", "onwsource", 0, "", 'Y');
        def(1, 2, "CHARGRAPHIC", "CHARG", "HEX8");
        def(2, 3, "HEXIMAGE8");
        simple("PLIASCII", "pliAscii", 3, "PPJ", 'V');
        simple("PLIEBCDIC", "pliEbcdic", 3, "PPJ", 'V');
        // floating point
        simple("ISNAN", "isNan", 1, "D", 'B');
        simple("ISINF", "isInf", 1, "D", 'B');
        simple("ISFINITE", "isFinite", 1, "D", 'B');
        simple("ISNORMAL", "isNormal", 1, "D", 'B');
        simple("ISZERO", "isZero", 1, "D", 'B');
        simple("EXPONENT", "exponent", 1, "D", 'J');
        // dates and times
        simple("TIMESTAMP", "timestamp", 0, "", 'S').len = 26;
        simple("UTCDATETIME", "utcDatetime", 0, "", 'S').len = 17;
        simple("UTCSECS", "utcSecs", 0, "", 'D');
        simple("UTCMICROSECS", "utcMicrosecs", 0, "", 'L');
        simple("MICROSECS", "microsecs", 0, "SSJ", 'L');
        simple("MICROSECSTODATE", "microsecsToDate", 1, "LSJ", 'S');
        simple("MICROSECSTODAYS", "microsecsToDays", 1, "L", 'J');
        simple("DAYSTOMICROSECS", "daysToMicrosecs", 1, "J", 'L');
        simple("MAXDATE", "maxDate", 1, "S", 'S');
        simple("MINDATE", "minDate", 1, "S", 'S');
        simple("JULIANTOSMF", "julianToSmf", 1, "S", 'S').len = 4;
        simple("SMFTOJULIAN", "smfToJulian", 1, "S", 'S').len = 7;
        simple("STCKTODATE", "stckToDate", 1, "LS", 'S');

        // ---- rewritten into other expressions, or typed here (see resolve)
        def(3, 3, "BETWEEN", "BETWEENEXCLUSIVE", "BETWEENLEFTEXCLUSIVE", "BETWEENRIGHTEXCLUSIVE", "IFTHENELSE");
        def(2, 64, "INLIST");
        def(3, 4, "SUBTRACT");
        def(1, 3, "FIXEDBIN", "FIXEDDEC");
        def(1, 2, "FLOATBIN", "FLOATDEC", "DIMENSION", "ROUNDAWAYFROMZERO");
        def(2, 2, "ROUNDTOEVEN");
        def(1, 1, "POPCNT", "ICLZ", "PRED", "SUCC", "PLACES", "RADIX", "MAXEXP", "MINEXP", "MAXVAL", "MINVAL");
        def(0, 0, "SOURCEFILE", "SOURCELINE", "ISMAIN");
        // batch 2: buffers, Unicode, arrays, casts
        simple("MEMINDEX", "memIndex", 3, "PJQJ", 'L');
        simple("MEMSEARCH", "memSearch", 3, "PJS", 'L');
        simple("MEMSEARCHR", "memSearchr", 3, "PJS", 'L');
        simple("MEMVERIFY", "memVerify", 3, "PJS", 'L');
        simple("MEMVERIFYR", "memVerifyr", 3, "PJS", 'L');
        simple("MEMCOLLAPSE", "memCollapse", 5, "PJPJSJ", 'L');
        simple("MEMSQUEEZE", "memSqueeze", 5, "PJPJSJ", 'L');
        simple("MEMREPLACE", "memReplace", 8, "PJPJPJPJJJ", 'L');
        simple("CHECKSUM", "checksum", 2, "PJ", 'L');
        simple("ULENGTH", "ulength", 1, "U", 'J');
        simple("ULENGTH8", "ulength8", 1, "U", 'J');
        simple("ULENGTH16", "ulength16", 1, "U", 'J');
        simple("UPOS", "upos", 2, "UJ", 'J');
        simple("USUBSTR", "usubstr", 3, "UJJ", 'U');
        simple("UVALID", "uvalid", 1, "U", 'J');
        simple("UWIDTH", "uwidth", 2, "UJ", 'J');
        simple("USUPPLEMENTARY", "usupplementary", 1, "U", 'J');
        simple("UTF8TOCHAR", "utf8ToChar", 1, "SJ", 'S');
        simple("UTF8TOWCHAR", "utf8ToWchar", 1, "S", 'W');
        simple("UTF8STG", "utf8Stg", 1, "S", 'J');
        def(2, 2, "INARRAY");
        def(2, 4, "BINSEARCH");
        def(1, 1, "QUICKSORT", "ISIGNED", "IUNSIGNED", "PRECVAL", "SCALEVAL", "VALID");
        def(2, 3, "ALLCOMPARE");
        def(1, 3, "SIGNED", "UNSIGNED");
        def(0, 0, "PACKAGENAME");
        // batch 3: conditions, pictures, areas, entries
        simple("ONLINE", "onLine", 0, "", 'J');
        simple("ONPROCEDURE", "onloc", 0, "", 'S');
        simple("ONCONDID", "onCondId", 0, "", 'J');
        simple("ONCONDCOND", "onCondCond", 0, "", 'S');
        simple("ONSUBCODE2", "onSubcode2", 0, "", 'J');
        simple("ONAREA", "onArea", 0, "", 'S');
        simple("ONPACKAGE", "onPackage", 0, "", 'S');
        simple("ONTEXT", "onText", 0, "", 'S');
        simple("ONACTUAL", "onActual", 0, "", 'S');
        simple("ONEXPECTED", "onExpected", 0, "", 'S');
        simple("ONOPERATOR", "onOperator", 0, "", 'S');
        simple("ONGSOURCE", "onGsource", 0, "", 'G');
        simple("SYSTEM", "system", 1, "S", 'J');
        simple("ALLOCSIZE", "allocSize", 1, "P", 'J');
        simple("AVAILABLEAREA", "availableArea", 1, "A", 'L');
        simple("ALLOCNEXT", "allocNext", 2, "JA", 'P');
        simple("ALLOCATE", "allocate", 1, "JA", 'P');
        def(2, 2, "SCALE", "EDIT", "PICSPEC", "QUICKSORTX");
        def(2, 3, "MPSTR");
        def(1, 2, "VALIDVALUE");
        def(1, 1, "ENTRYADDR");
        def(0, 0, "NULLENTRY");
        def(3, 5, "BINSEARCHX");
        def(0, 0, "ONPROC");
        // batch 4
        simple("CS", "cs", 3, "PPJ", 'J');
        simple("CDS", "cds", 3, "PPJ", 'J');
        simple("CHECKSTG", "checkStg", 0, "P", 'B');
        simple("ALLOC31", "allocate", 1, "J", 'P');
        def(0, 0, "VARGLIST");
        def(1, 1, "VARGSIZE", "THREADID", "INDICATORS", "LOCSTG", "HBOUNDACROSS", "LBOUNDACROSS");
        def(1, 2, "LOCVAL", "LOCNEWSPACE");
        def(2, 3, "LOCNEWVALUE");
        def(2, 2, "FOLDEDFULLMATCH", "FOLDEDSIMPLEMATCH");
        def(4, 6, "REGEX");
        // batch 5: workstation files
        def(1, 1, "FILEOPEN", "FILETELL", "FILEID");
        def(0, 1, "FILENEW");
        def(3, 3, "FILEREAD", "FILEWRITE", "FILESEEK");
        def(2, 2, "FILEDDINT", "FILEDDTEST", "FILEDDWORD");
        def(2, 2, "OFFSETADD", "OFFSETSUBTRACT", "OFFSETDIFF");
        def(1, 1, "OFFSETVALUE");
    }

    /**
     * A built-in done by one static method of pli.runtime.RTX, with an overload for each number of
     * arguments it can be given. args: one letter for each argument, in order: S a string (CHARACTER),
     * J or L an integer, D a float, P a pointer; ret: S a string, B a BIT(1), J FIXED BIN(31),
     * L FIXED BIN(63), D FLOAT BIN(53), V none (a subroutine).
     */
    static final class Simple {
        final String method, args;
        final char ret;
        /** a result of ret S: CHARACTER(len) if len > 0, else CHARACTER VARYING */
        int len;

        Simple(String method, String args, char ret) {
            this.method = method;
            this.args = args;
            this.ret = ret;
        }
    }

    private static Simple simple(String name, String method, int min, String args, char ret) {
        Simple s = new Simple(method, args, ret);
        SIMPLE.put(name, s);
        def(min, args.length(), name);
        return s;
    }

    static Simple simpleOf(String n) { return SIMPLE.get(n); }

    /** built-in subroutines: used with CALL */
    static boolean isSubroutine(String n) {
        return n.equals("PLIRETC") || n.equals("PLIFREE") || n.equals("PLIMOVE") || n.equals("PLIOVER") || n.equals("PLIFILL")
                || n.equals("PLIDUMP") || n.equals("PLISAXA") || n.equals("PLISAXB") || n.startsWith("PLISRT")
                || n.equals("PLIASCII") || n.equals("PLIEBCDIC") || n.equals("QUICKSORT") || n.equals("QUICKSORTX");
    }

    static boolean isBuiltin(String name) {
        return ARITY.containsKey(name);
    }

    static String canonical(String n) {
        switch (n) {
            case "BIN": return "BINARY";
            case "DEC": return "DECIMAL";
            case "CHARACTER": return "CHAR";
            case "CENTRE": case "CENTERLEFT": case "CENTRELEFT": return "CENTER";
            case "CENTRERIGHT": return "CENTERRIGHT";
            case "ONPROC": return "ONPROCEDURE";
            case "OFFSETADD": return "POINTERADD";
            case "OFFSETSUBTRACT": return "POINTERSUBTRACT";
            case "OFFSETDIFF": return "POINTERDIFF";
            case "OFFSETVALUE": return "POINTERVALUE";
            case "CHARVAL": return "BYTE";
            case "SQRTF": return "SQRT";
            case "PROCNAME": return "PROCEDURENAME";
            case "LOC": return "LOCATION";
            case "BITLOC": return "BITLOCATION";
            case "CURRENTSIZE": return "CURRENTSTORAGE";
            case "PLIOVER": return "PLIMOVE";
            case "ALLOCN": return "ALLOCATION";
            case "PTR": return "POINTER";
            case "CPLN": return "COMPLETION";
            case "COMPLEX": return "CPLX";
            case "SYSNULL": return "NULL";
            case "STG": case "SIZE": return "STORAGE";
            case "CSTG": return "CURRENTSTORAGE";
            case "BINVALUE": return "BINARYVALUE";
            case "PTRVALUE": return "POINTERVALUE";
            case "PTRADD": return "POINTERADD";
            case "PTRSUBTRACT": return "POINTERSUBTRACT";
            case "PTRDIFF": return "POINTERDIFF";
            case "WCHAR": return "WIDECHAR";
            case "CHARG": return "CHARGRAPHIC";
            case "WHITESPACECOLLAPSE": return "WSCOLLAPSE16";
            case "WHITESPACEREPLACE": return "WSREPLACE16";
            case "XMLCLEAN": return "XMLSCRUB16";
            case "DIMENSION": return "DIM";
            case "ROUNDAWAYFROMZERO": return "ROUND";
            default: return n;
        }
    }

    /** STORAGE of a BASED variable without a pointer: its size must follow from its declaration (in lr.extra) */
    private static void staticSize(Ref lr, String raw, int line) {
        Symbols.Var v = lr.var;
        if (v == null || !v.based || lr.qualifier != null) return;
        long n = 1;
        if (lr.kind == RefKind.ARRAY) {
            for (Bound bd : v.dims) {
                Long lo = bd.lo == null ? Long.valueOf(1) : Resolver.constValue(bd.lo), hi = bd.hi == null ? null : Resolver.constValue(bd.hi);
                if (lo == null || hi == null || bd.star)
                    throw new CompileError(line, raw + "(" + v.qual + "): its bounds are not constant, so give a pointer (" + raw + "(P->X))");
                n *= Math.max(0, hi - lo + 1);
            }
        }
        if ((v.type.kind == Kind.CHAR || v.type.kind == Kind.BIT) && v.type.len < 0)
            throw new CompileError(line, raw + "(" + v.qual + "): its length is not constant, so give a pointer");
        lr.extra = n * v.type.bytes();
    }

    static Integer constInt(Expr e) {
        if (e instanceof NumLit && ((NumLit) e).text.matches("\\d+(#[SU]\\d+)?")) return Integer.parseInt(((NumLit) e).text.replaceAll("#.*", ""));
        if (e instanceof Unary && ((Unary) e).op.equals("-")) {
            Integer v = constInt(((Unary) e).e);
            return v == null ? null : -v;
        }
        if (e instanceof Unary && ((Unary) e).op.equals("+")) return constInt(((Unary) e).e);
        return null;
    }

    private static int needConst(Ref r, int i) {
        Integer v = constInt(r.args.get(i));
        if (v == null)
            throw new CompileError(r.line, "argument " + (i + 1) + " of " + r.builtin + " must be an integer constant");
        return v;
    }

    /**
     * Built-ins that stand for an expression made of other operations (BETWEEN, INLIST), or for a
     * constant (SOURCELINE, MAXVAL, PLACES ...): r becomes PLI$EXPR, whose one argument is that
     * expression, converted to r.extra (a Type) if that is set. null for any other built-in.
     */
    private static Type rewrite(Resolver res, Ref r, String n, String raw, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        Expr e;
        Type target = null;
        switch (n) {
            case "BETWEEN": case "BETWEENEXCLUSIVE": case "BETWEENLEFTEXCLUSIVE": case "BETWEENRIGHTEXCLUSIVE": {
                // (a <= x) & (x <= b), with < for an exclusive end
                boolean leftOpen = n.equals("BETWEENEXCLUSIVE") || n.equals("BETWEENLEFTEXCLUSIVE");
                boolean rightOpen = n.equals("BETWEENEXCLUSIVE") || n.equals("BETWEENRIGHTEXCLUSIVE");
                e = bin("&", bin(leftOpen ? "<" : "<=", a.get(1), a.get(0), line),
                        bin(rightOpen ? "<" : "<=", Resolver.copyExpr(a.get(0)), a.get(2), line), line);
                break;
            }
            case "INLIST": {
                // (x = y1) | (x = y2) | ...
                e = bin("=", a.get(0), a.get(1), line);
                for (int i = 2; i < a.size(); i++) e = bin("|", e, bin("=", Resolver.copyExpr(a.get(0)), a.get(i), line), line);
                break;
            }
            case "SOURCELINE":
                e = num(String.valueOf(res.lineMap != null ? res.lineMap.line(line) : line), line);
                break;
            case "SOURCEFILE": {
                String f = res.sourceName == null ? "" : res.lineMap != null ? res.lineMap.file(line, res.sourceName) : res.sourceName;
                e = new StrLit(f, false);
                e.line = line;
                break;
            }
            case "ISMAIN": {
                Symbols.Proc p = ctx.proc();
                e = new StrLit(p != null && p.isMain ? "1" : "0", true);
                e.line = line;
                break;
            }
            case "MAXVAL": case "MINVAL": {
                Type x = TypeRules.arithOperand(res.resolveExpr(a.get(0), b, ctx, false), line);
                if (x.kind == Kind.CPLX) throw new CompileError(line, raw + " needs a REAL value");
                target = x.unpictured();
                java.math.BigDecimal v = extreme(target, n.equals("MAXVAL"));
                e = v.signum() < 0 ? new Unary("-", num(numText(v.negate(), target), line)) : num(numText(v, target), line);
                e.line = line;
                break;
            }
            case "PRECVAL": case "SCALEVAL": {
                Type x = TypeRules.arithOperand(res.resolveExpr(a.get(0), b, ctx, false), line).unpictured();
                if (x.kind == Kind.CPLX) x = Type.FLT16;
                Type.BinScale bs = x.kind == Kind.BIN ? x.binScale() : null;
                long v;
                if (n.equals("PRECVAL")) v = bs != null ? bs.p : x.prec;
                else v = x.kind == Kind.FLT ? 0 : bs != null ? bs.q : x.kind == Kind.DEC ? x.scale : 0;
                e = v < 0 ? new Unary("-", num(String.valueOf(-v), line)) : num(String.valueOf(v), line);
                e.line = line;
                target = Type.BIN31;
                break;
            }
            case "VALIDVALUE": {
                // VALUELIST(a, b, c): INLIST(y, a, b, c); VALUERANGE(lo, hi): lo <= y & y <= hi
                Expr x0 = a.get(0);
                if (!(x0 instanceof Ref)) throw new CompileError(line, "VALIDVALUE needs a variable declared with VALUELIST or VALUERANGE");
                res.resolveExpr(x0, b, ctx, false);
                Symbols.Var v = ((Ref) x0).var;
                if (v == null || v.valueList == null && v.rangeLo == null)
                    throw new CompileError(line, "VALIDVALUE needs a variable declared with VALUELIST or VALUERANGE, not " + ((Ref) x0).fullName());
                Expr y = a.size() > 1 ? a.get(1) : x0;
                if (v.valueList != null) {
                    e = null;
                    for (Expr c : v.valueList) {
                        Expr eq = bin("=", Resolver.copyExpr(y), Resolver.copyExpr(c), line);
                        e = e == null ? eq : bin("|", e, eq, line);
                    }
                } else {
                    e = bin("&", bin("<=", Resolver.copyExpr(v.rangeLo), Resolver.copyExpr(y), line),
                            bin("<=", Resolver.copyExpr(y), Resolver.copyExpr(v.rangeHi), line), line);
                }
                break;
            }
            case "INDICATORS": {
                // the members of the structure at its next level: a constant
                Expr x0 = a.get(0);
                Symbols.Var v = x0 instanceof Ref ? res.lookupVar((Ref) x0, b) : null;
                if (v == null || !v.structure || v.decl == null)
                    throw new CompileError(line, "INDICATORS needs a structure");
                e = num(String.valueOf(v.decl.members.size()), line);
                target = Type.BIN31;
                break;
            }
            case "LOCSTG": {
                // the storage of the values the LOCATES offsets of x locate: each hidden variable's, times the offsets
                Expr x0 = a.get(0);
                if (!(x0 instanceof Ref) || ((Ref) x0).args != null)
                    throw new CompileError(line, "LOCSTG needs a variable (without subscripts) that is or holds OFFSETs declared with LOCATES");
                Ref xr = (Ref) x0;
                Symbols.Var v = res.lookupVar(xr, b);
                if (v == null) throw new CompileError(line, "LOCSTG: " + xr.fullName() + " is not a variable");
                e = null;
                for (Symbols.Var l : v.root.leaves) {
                    if (l.locatesName == null || l != v && !l.qual.startsWith(v.qual + ".")) continue;
                    Ref stg = new Ref(new ArrayList<>(List.of("STORAGE")),
                            new ArrayList<>(List.of(new Ref(new ArrayList<>(List.of(l.locatesName)), null))));
                    stg.line = stg.args.get(0).line = line;
                    Expr term = stg;
                    int nd = l.dims == null ? 0 : l.dims.size();
                    for (int k = 1; k <= nd; k++) {
                        Ref dim = new Ref(new ArrayList<>(List.of("DIM")),
                                new ArrayList<>(List.of(res.leafRef(xr, l, List.of(), line), num(String.valueOf(k), line))));
                        dim.line = line;
                        term = bin("*", term, dim, line);
                    }
                    e = e == null ? term : bin("+", e, term, line);
                }
                if (e == null) throw new CompileError(line, "LOCSTG: " + xr.fullName() + " holds no OFFSET declared with LOCATES");
                target = Type.bin(63);
                break;
            }
            case "PACKAGENAME": {
                String name = res.packageName;
                if (name == null) {
                    Symbols.Proc p = ctx.proc();
                    while (p != null && p.parentProc != null) p = p.parentProc;
                    name = p == null ? "" : p.name;
                }
                e = new StrLit(name.toUpperCase(), false);
                e.line = line;
                target = Type.chr(name.length(), false);
                break;
            }
            case "ALLCOMPARE": {
                // the leaves of x and y compared one by one, the results joined with &
                String op = "=";
                if (a.size() > 2) {
                    if (!(a.get(2) instanceof StrLit) || ((StrLit) a.get(2)).bit)
                        throw new CompileError(line, "ALLCOMPARE: the third argument must be a constant such as 'LT'");
                    String z = ((StrLit) a.get(2)).value.trim().toUpperCase();
                    switch (z) {
                        case "EQ": op = "="; break;
                        case "NE": op = "^="; break;
                        case "LT": op = "<"; break;
                        case "LE": op = "<="; break;
                        case "GT": op = ">"; break;
                        case "GE": op = ">="; break;
                        default: throw new CompileError(line, "ALLCOMPARE: the comparison must be EQ, NE, LT, LE, GT or GE, not '" + z + "'");
                    }
                }
                List<Ref> xs = res.leafRefsOf(a.get(0), b, ctx, raw, line), ys = res.leafRefsOf(a.get(1), b, ctx, raw, line);
                if (xs.size() != ys.size())
                    throw new CompileError(line, "ALLCOMPARE needs two structures with the same number of elementary members (" + xs.size() + " and " + ys.size() + ")");
                e = null;
                for (int i = 0; i < xs.size(); i++) {
                    Expr c = bin(op, xs.get(i), ys.get(i), line);
                    if (res.isArrayLeaf(xs.get(i))) {
                        Ref all = new Ref(new ArrayList<>(List.of("ALL")), new ArrayList<>(List.of(c)));
                        all.line = line;
                        c = all;
                    }
                    e = e == null ? c : bin("&", e, c, line);
                }
                break;
            }
            case "PLACES": case "RADIX": case "MAXEXP": case "MINEXP": {
                Type x = TypeRules.arithOperand(res.resolveExpr(a.get(0), b, ctx, false), line);
                if (x.kind != Kind.FLT) throw new CompileError(line, raw + " needs a REAL FLOAT value");
                boolean shortF = x.prec <= 6 || Resolver.MAP_IBM.get() && (x.flags & Type.SHORT) != 0;
                boolean hex = res.dataRuntime != null && res.dataRuntime.contains("HEXADEC");
                long v;
                switch (n) {
                    case "PLACES": v = hex ? (shortF ? 6 : 14) : (shortF ? 24 : 53); break;
                    case "RADIX": v = hex ? 16 : 2; break;
                    case "MAXEXP": v = hex ? 63 : (shortF ? 128 : 1024); break;
                    default: v = hex ? -64 : (shortF ? -125 : -1021);
                }
                e = v < 0 ? new Unary("-", num(String.valueOf(-v), line)) : num(String.valueOf(v), line);
                e.line = line;
                target = Type.BIN31;
                break;
            }
            default:
                return null;
        }
        r.builtin = "PLI$EXPR";
        r.args = new ArrayList<>(List.of(e));
        r.extra = target;
        Type t = res.resolveExpr(e, b, ctx, false);
        return target != null ? target : t;
    }

    static final Type WCHARVAR = Type.chr(32767, true, Type.WIDE);
    static final Type UCHARVAR = Type.chr(32767, true, Type.UCHAR);

    /**
     * QUICKSORTX(x, f), BINSEARCHX(x, p, f [, n [, m]]) and ENTRYADDR(e): built-ins with an ENTRY argument,
     * which is a value, not a call. For the first two the arguments become ADDR(x), STORAGE(x), f and the rest.
     */
    private static Type withEntry(Resolver res, Ref r, String n, String raw, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        switch (n) {
            case "ENTRYADDR":
                if (a.get(0) instanceof Ref && ((Ref) a.get(0)).names.size() == 1 && ((Ref) a.get(0)).names.get(0).equals("NULLENTRY")
                        && res.lookupVar((Ref) a.get(0), b) == null) {
                    res.resolveExpr(a.get(0), b, ctx, false); // ENTRYADDR(NULLENTRY()) is SYSNULL
                    return Type.PTR;
                }
                res.resolveEntryArg(a.get(0), b, ctx, raw + ": the argument");
                return Type.PTR;
            case "NULLENTRY":
                return Type.ENTRY;
            case "VARGLIST": {
                Symbols.Proc p = ctx instanceof Symbols.Proc ? (Symbols.Proc) ctx : null;
                if (p == null || p.params.isEmpty() || !p.params.get(p.params.size() - 1).list)
                    throw new CompileError(line, "VARGLIST can be used only in a procedure whose last parameter has the LIST attribute"
                            + " (not in an ON-unit, nor in a procedure inside it)");
                p.usesVarglist = true;
                return Type.PTR;
            }
            case "VARGSIZE": {
                // STORAGE(x), rounded up to a multiple of 4
                Ref stg = new Ref(new ArrayList<>(List.of("STORAGE")), new ArrayList<>(List.of(a.get(0))));
                stg.line = line;
                res.resolveExpr(stg, b, ctx, false);
                r.args = new ArrayList<>(List.of(stg));
                return Type.BIN31;
            }
            case "QUICKSORTX": case "BINSEARCHX": {
                boolean sort = n.equals("QUICKSORTX");
                Expr x = a.get(0);
                if (!(x instanceof Ref) || ((Ref) x).args != null)
                    throw new CompileError(line, raw + " needs a one-dimensional array (without subscripts) as its first argument");
                Symbols.Var v = res.lookupVar((Ref) x, b);
                if (v == null || v.dims == null || v.dims.size() != 1)
                    throw new CompileError(line, raw + " needs a one-dimensional array as its first argument");
                if (sort && v.based) throw new CompileError(line, "QUICKSORTX of a BASED array is not supported");
                Expr f = a.get(sort ? 1 : 2);
                Symbols.Proc p = res.resolveEntryArg(f, b, ctx, raw + ": the compare function");
                if (p != null && p.checked && (p.params.size() != 2 || p.params.get(0).type.kind != Kind.PTR
                        || p.params.get(1).type.kind != Kind.PTR || !p.ret.isNumeric()))
                    throw new CompileError(line, raw + ": the compare function " + ((Ref) f).fullName()
                            + " takes two POINTER parameters and RETURNS(FIXED BIN(31))");
                List<Expr> out = new ArrayList<>();
                Ref addr = new Ref(new ArrayList<>(List.of("ADDR")), new ArrayList<>(List.of(Resolver.copyExpr(x))));
                Ref stg = new Ref(new ArrayList<>(List.of("STORAGE")), new ArrayList<>(List.of(Resolver.copyExpr(x))));
                addr.line = stg.line = line;
                res.resolveExpr(addr, b, ctx, false);
                res.resolveExpr(stg, b, ctx, false);
                out.add(addr);
                out.add(stg);
                out.add(f);
                if (!sort) {
                    Type key = res.resolveExpr(a.get(1), b, ctx, false);
                    if (key.kind != Kind.PTR) throw new CompileError(line, raw + ": argument 2 must be the address of the key (a POINTER)");
                    out.add(a.get(1));
                    for (int i = 3; i < a.size(); i++) {
                        TypeRules.arithOperand(res.resolveExpr(a.get(i), b, ctx, false), line);
                        out.add(a.get(i));
                    }
                }
                r.args = out;
                return sort ? Type.VOID : Type.bin(63);
            }
            default:
                return null;
        }
    }

    /**
     * how INARRAY, BINSEARCH and QUICKSORT compare elements of type e (as they are held in a PArr):
     * 'L' (long), 'U' (unsigned long), 'D' (double), 'B' (BigDecimal), 'S' (string); 0 if they cannot
     */
    static char sortKind(Type e) {
        if (e.numericPic()) return 0;
        switch (e.kind) {
            case BIN: return e.decimalBase && e.ord() == null ? 0 : (e.flags & Type.UNSIGNED) != 0 ? 'U' : 'L';
            case FLT: return 'D';
            case DEC: return 'B';
            case CHAR: case BIT: return 'S';
            default: return 0;
        }
    }

    private static pli.runtime.Pic picOf(String text, String fn, int line) {
        try {
            return pli.runtime.Pic.of(text);
        } catch (RuntimeException e) {
            throw new CompileError(line, fn + ": '" + text + "' is not a valid picture (" + e.getMessage() + ")");
        }
    }

    /** ISIGNED, IUNSIGNED, POPCNT ...: x as a FIXED BINARY integer (x itself if it is one) */
    static Type integerSource(Type x0, String raw, int line) {
        Type x = TypeRules.arithOperand(x0, line);
        if (x.kind == Kind.CPLX) throw new CompileError(line, raw + " needs a REAL value");
        x = x.unpictured();
        if (x.kind == Kind.BIN && !x.decimalBase && x.binScale() == null) return x;
        Type c = conversion("FIXEDBIN", x, null, null, raw, line);
        Type.BinScale bs = c.binScale();
        return Type.bin(bs != null ? bs.p : c.prec);
    }

    private static Binary bin(String op, Expr l, Expr r, int line) {
        Binary x = new Binary(op, l, r);
        x.line = line;
        return x;
    }

    private static NumLit num(String text, int line) {
        NumLit x = new NumLit(text);
        x.line = line;
        return x;
    }

    /** the largest (or smallest) value of an arithmetic type */
    private static java.math.BigDecimal extreme(Type t, boolean max) {
        java.math.BigDecimal two = java.math.BigDecimal.valueOf(2), ten = java.math.BigDecimal.TEN;
        switch (t.kind) {
            case FLT: {
                java.math.BigDecimal h = new java.math.BigDecimal(t.prec <= 6 ? (double) Float.MAX_VALUE : Double.MAX_VALUE);
                return max ? h : h.negate();
            }
            case DEC: {
                java.math.BigDecimal m = ten.pow(t.prec).subtract(java.math.BigDecimal.ONE).movePointLeft(t.scale);
                return max ? m : m.negate();
            }
            default: { // BIN
                if (t.decimalBase) {
                    java.math.BigDecimal m = ten.pow(t.prec).subtract(java.math.BigDecimal.ONE);
                    return max ? m : m.negate();
                }
                Type.BinScale bs = t.binScale();
                int p = bs != null ? bs.p : t.prec, q = bs != null ? bs.q : 0;
                boolean unsigned = (t.flags & Type.UNSIGNED) != 0;
                java.math.BigDecimal m = max ? two.pow(p).subtract(java.math.BigDecimal.ONE) : unsigned ? java.math.BigDecimal.ZERO : two.pow(p).negate();
                return q >= 0 ? m.divide(two.pow(q)) : m.multiply(two.pow(-q));
            }
        }
    }

    private static String numText(java.math.BigDecimal v, Type t) {
        if (t.kind == Kind.FLT) return String.valueOf(v.doubleValue()).replace("E", "E+").replace("E+-", "E-");
        return v.toPlainString();
    }

    /** FIXEDBIN, FIXEDDEC, FLOATBIN and FLOATDEC: the result type, from x and the precision p and scale q given */
    private static Type conversion(String n, Type x0, Integer p, Integer q, String raw, int line) {
        Type x = TypeRules.arithOperand(x0, line);
        if (x.kind == Kind.CPLX) throw new CompileError(line, raw + " needs a REAL value");
        x = x.unpictured();
        Type.BinScale bs = x.kind == Kind.BIN ? x.binScale() : null;
        switch (n) {
            case "FIXEDBIN": {
                if (p != null) {
                    if (p < 1 || p > 63) throw new CompileError(line, raw + ": the precision must be 1 to 63");
                    return q != null && q != 0 ? Type.binScaled(p, q) : Type.bin(p);
                }
                if (x.kind == Kind.BIN && !x.decimalBase) return x;
                if (x.kind == Kind.FLT) return Type.bin(Math.min(63, (int) Math.ceil(x.prec * 3.32)));
                int dp = Math.min(63, 1 + (int) Math.ceil(x.prec * 3.32));
                return x.kind == Kind.DEC && x.scale > 0 ? Type.binScaled(dp, (int) Math.ceil(x.scale * 3.32)) : Type.bin(dp);
            }
            case "FIXEDDEC": {
                if (p != null) {
                    if (p < 1 || p > 31) throw new CompileError(line, raw + ": the precision must be 1 to 31");
                    int sc = q == null ? 0 : q;
                    if (sc != 0) return Type.dec(p, sc);
                    return p <= 18 ? Type.fixedDec(p) : Type.dec(p, 0);
                }
                if (x.kind == Kind.DEC || x.decimalBase) return x;
                if (x.kind == Kind.FLT) return x.prec <= 18 ? Type.fixedDec(x.prec) : Type.dec(x.prec, 0);
                if (bs != null) return Type.dec(Math.min(31, (int) Math.ceil(bs.p / 3.32) + 1), Math.max(0, (int) Math.ceil(bs.q / 3.32)));
                return Type.fixedDec(Math.min(18, (int) Math.ceil(x.prec / 3.32) + 1));
            }
            case "FLOATBIN": {
                if (p != null) {
                    if (p < 1 || p > 64) throw new CompileError(line, raw + ": the precision must be 1 to 64");
                    int d = Math.max(1, Math.min(17, (int) Math.ceil(p * 0.30103)));
                    return p <= 21 ? Type.fltShort(d) : Type.flt(d);
                }
                if (x.kind == Kind.FLT) return x;
                if (x.kind == Kind.DEC || x.decimalBase) return Type.flt(Math.max(1, Math.min(17, x.prec)));
                return Type.flt(Math.max(1, Math.min(17, (int) Math.ceil((bs != null ? bs.p : x.prec) * 0.30103))));
            }
            default: { // FLOATDEC
                if (p != null) {
                    if (p < 1 || p > 34) throw new CompileError(line, raw + ": the precision must be 1 to 34");
                    return Type.flt(Math.min(17, p));
                }
                if (x.kind == Kind.FLT) return x;
                if (x.kind == Kind.DEC || x.decimalBase) return Type.flt(Math.max(1, Math.min(17, x.prec)));
                return Type.flt(Math.max(1, Math.min(17, (int) Math.ceil((bs != null ? bs.p : x.prec) * 0.30103))));
            }
        }
    }

    private static Type flt(Type t) {
        return Type.flt(t.kind == Kind.FLT ? t.prec : TypeRules.DEFAULT_FLOAT_DIGITS);
    }

    static Type resolve(Resolver res, Ref r, Block b, Ctx ctx) {
        String raw = r.builtin;
        int[] ar = ARITY.get(raw);
        String n = canonical(raw);
        r.builtin = n;
        if (r.names.size() != 1) throw new CompileError(r.line, "bad reference to built-in " + raw);
        if (r.args == null) {
            if (ar[0] > 0) throw new CompileError(r.line, raw + " needs arguments");
            r.args = new ArrayList<>();
        }
        List<Expr> a = r.args;
        if (a.size() < ar[0] || a.size() > ar[1])
            throw new CompileError(r.line, raw + " takes " + (ar[0] == ar[1] ? String.valueOf(ar[0]) : ar[0] + " to " + ar[1])
                    + " argument(s), but " + a.size() + " were given");
        Type rewritten = rewrite(res, r, n, raw, b, ctx);
        if (rewritten != null) return rewritten;
        Type withEntry = withEntry(res, r, n, raw, b, ctx);
        if (withEntry != null) return withEntry;
        if (n.equals("SUBTRACT")) {
            // SUBTRACT(x, y, p [, q]) is ADD(x, -y, p [, q])
            Unary neg = new Unary("-", a.get(1));
            neg.line = r.line;
            a.set(1, neg);
            n = "ADD";
            r.builtin = n;
        }
        Type special = resolveSpecial(res, r, n, raw, b, ctx);
        if (special != null) return special;
        int arrayAt = n.equals("SUM") || n.equals("PROD") || n.equals("HBOUND") || n.equals("LBOUND") || n.equals("DIM")
                || n.equals("BINSEARCH") || n.equals("QUICKSORT") ? 0 : n.equals("INARRAY") ? 1 : -1;
        boolean arrayFirst = arrayAt == 0;
        List<Type> t = new ArrayList<>();
        for (int i = 0; i < a.size(); i++) {
            Type ti = res.resolveExpr(a.get(i), b, ctx, i == arrayAt);
            if (ti.kind == Kind.VOID) throw new CompileError(r.line, "argument " + (i + 1) + " of " + raw + " has no value");
            Simple si = SIMPLE.get(n);
            boolean ptrArg = si != null && i < si.args.length() && ("PQ".indexOf(si.args.charAt(i)) >= 0 && ti.kind == Kind.PTR || si.args.charAt(i) == 'A' && ti.kind == Kind.AREA);
            if (n.equals("THREADID") && ti.kind == Kind.TASK) ptrArg = true;
            if (!ti.isData() && i != arrayAt && !ptrArg)
                throw new CompileError(r.line, "argument " + (i + 1) + " of " + raw + " cannot be a " + ti);
            t.add(ti);
        }
        if (arrayAt >= 0) {
            Expr x = a.get(arrayAt);
            if (!(x instanceof Ref) || ((Ref) x).kind != RefKind.ARRAY)
                throw new CompileError(r.line, raw + " needs an array (without subscripts) as its " + (arrayAt == 0 ? "first" : "second") + " argument");
        }
        int line = r.line;
        Simple sm = SIMPLE.get(n);
        if (sm != null) {
            for (int i = 0; i < t.size(); i++) {
                char k = sm.args.charAt(i);
                if (k == 'P') {
                    if (t.get(i).kind != Kind.PTR) throw new CompileError(line, "argument " + (i + 1) + " of " + raw + " must be a POINTER");
                } else if (k == 'S' || k == 'Q' && t.get(i).kind != Kind.PTR) {
                    if (!t.get(i).isString() && !t.get(i).isNumeric() || t.get(i).wide())
                        throw new CompileError(line, "argument " + (i + 1) + " of " + raw + " must be a CHARACTER string");
                } else if (k == 'U') {
                    if (t.get(i).kind != Kind.CHAR || (t.get(i).flags & Type.GRAPHIC) != 0)
                        throw new CompileError(line, "argument " + (i + 1) + " of " + raw + " must be a CHARACTER or WIDECHAR string");
                } else if (k == 'A') {
                    if (t.get(i).kind != Kind.AREA) throw new CompileError(line, "argument " + (i + 1) + " of " + raw + " must be an AREA");
                } else if (k == 'Q') {
                    // a pointer
                } else {
                    TypeRules.arithOperand(t.get(i), line);
                }
            }
            switch (sm.ret) {
                case 'S': return sm.len > 0 ? Type.chr(sm.len, false) : Type.CHARVAR;
                case 'W': return WCHARVAR;
                case 'Y': return UCHARVAR;
                case 'P': return Type.PTR;
                case 'G': return Type.chr(32767, true, Type.GRAPHIC);
                case 'U': return t.get(0).wide() ? WCHARVAR : Type.CHARVAR;
                case 'B': return Type.bit(1);
                case 'J': return Type.BIN31;
                case 'L': return Type.bin(63);
                case 'D': return Type.FLT16;
                default: return Type.VOID;
            }
        }
        switch (n) {
            case "FOLDEDFULLMATCH": case "FOLDEDSIMPLEMATCH":
                for (int i = 0; i < 2; i++)
                    if (!t.get(i).isData() || t.get(i).kind == Kind.CPLX)
                        throw new CompileError(line, raw + " needs computational values (strings to compare)");
                return Type.BIN31;
            case "THREADID":
                if (t.get(0).kind != Kind.TASK) throw new CompileError(line, "THREADID needs a TASK (set by ATTACH ... THREAD(t))");
                return Type.PTR;
            case "REGEX": {
                for (int i = 0; i < 2; i++) {
                    Expr x = a.get(i);
                    if (!(x instanceof Ref) || (((Ref) x).kind != RefKind.SCALAR && ((Ref) x).kind != RefKind.ELEMENT)
                            || t.get(i).kind != Kind.BIN || t.get(i).binScale() != null)
                        throw new CompileError(line, "argument " + (i + 1) + " of REGEX must be a FIXED BINARY variable (it is set to the "
                                + (i == 0 ? "index" : "length") + " of the match)");
                }
                for (int i = 2; i < 4; i++)
                    if (!t.get(i).isString() || t.get(i).wide() || t.get(i).kind == Kind.BIT)
                        throw new CompileError(line, "argument " + (i + 1) + " of REGEX must be a CHARACTER string");
                for (int i = 4; i < a.size(); i++) TypeRules.arithOperand(t.get(i), line);
                return Type.BIN31;
            }
            case "SCALE": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                if (x.kind != Kind.FLT) throw new CompileError(line, "SCALE needs a REAL FLOAT value");
                TypeRules.arithOperand(t.get(1), line);
                return x.unpictured();
            }
            case "EDIT": {
                if (!t.get(0).isData() || !t.get(0).isString() && !t.get(0).isNumeric())
                    throw new CompileError(line, "EDIT needs a computational value");
                if (!t.get(1).isString()) throw new CompileError(line, "EDIT: the picture must be a CHARACTER string, such as 'ZZ9V.99'");
                if (a.get(1) instanceof StrLit) return Type.chr(picOf(((StrLit) a.get(1)).value, raw, line).len, false);
                return Type.CHARVAR;
            }
            case "PICSPEC": {
                if (!(a.get(1) instanceof StrLit) || ((StrLit) a.get(1)).bit)
                    throw new CompileError(line, "PICSPEC: the picture must be a character constant, such as '(5)9'");
                pli.runtime.Pic pc = picOf(((StrLit) a.get(1)).value, raw, line);
                Type x = t.get(0);
                if (x.kind != Kind.CHAR || x.varying || x.len < 0 || x.pic != null || x.wide())
                    throw new CompileError(line, "PICSPEC needs a CHARACTER string of a fixed length (not VARYING)");
                if (x.len != pc.len)
                    throw new CompileError(line, "PICSPEC: picture '" + pc.text + "' holds " + pc.len + " characters, but the string has " + x.len);
                return Type.picture(pc);
            }
            case "MPSTR": {
                if (!t.get(0).isData() || !t.get(1).isData()) throw new CompileError(line, "MPSTR needs computational values");
                if (a.size() > 2) {
                    TypeRules.arithOperand(t.get(2), line);
                    Integer k = constInt(a.get(2));
                    return k != null ? Type.chr(k, false) : Type.CHARVAR;
                }
                return Type.CHARVAR;
            }
            case "INARRAY": case "BINSEARCH": case "QUICKSORT": {
                int at = n.equals("INARRAY") ? 1 : 0;
                Ref arr = (Ref) a.get(at);
                if (arr.var == null || arr.var.dims == null || arr.var.dims.size() != 1)
                    throw new CompileError(line, raw + " needs a one-dimensional array");
                Type e = t.get(at);
                if (sortKind(e) == 0)
                    throw new CompileError(line, raw + ": the elements must be FIXED, FLOAT, CHARACTER or BIT (not " + e + ")");
                if (!n.equals("QUICKSORT")) {
                    Type key = t.get(1 - at);
                    if (sortKind(e) == 'S' ? !key.isString() && !key.isNumeric() : !key.isNumeric())
                        throw new CompileError(line, raw + ": the value searched for cannot be compared with the elements (" + key + ")");
                    for (int i = 2; i < t.size(); i++) TypeRules.arithOperand(t.get(i), line);
                }
                if (n.equals("QUICKSORT") && arr.var.based)
                    throw new CompileError(line, "QUICKSORT of a BASED array is not supported");
                return n.equals("INARRAY") ? Type.bit(1) : n.equals("BINSEARCH") ? Type.bin(63) : Type.VOID;
            }
            case "SIGNED": case "UNSIGNED": {
                Type c = conversion("FIXEDBIN", t.get(0), a.size() > 1 ? needConst(r, 1) : null, a.size() > 2 ? needConst(r, 2) : null, raw, line);
                Type.BinScale bs = c.binScale();
                if (n.equals("SIGNED")) {
                    if ((c.flags & Type.UNSIGNED) == 0) return c;
                    return Type.bin(Math.min(63, c.prec));
                }
                if (bs != null && bs.q != 0) throw new CompileError(line, "UNSIGNED needs an integer (no scale factor)");
                int p = bs != null ? bs.p : c.prec;
                if ((c.flags & Type.UNSIGNED) == 0 && a.size() == 1 && (p == 7 || p == 15 || p == 31 || p == 63)) p++;
                return Type.binUnsigned(Math.min(64, p));
            }
            case "ISIGNED": case "IUNSIGNED": {
                Type x = integerSource(t.get(0), raw, line);
                boolean uns = (x.flags & Type.UNSIGNED) != 0;
                int p = x.prec;
                if (n.equals("ISIGNED")) return Type.bin(uns && (p == 8 || p == 16 || p == 32 || p == 64) ? p - 1 : Math.min(p, 63));
                return Type.binUnsigned(Math.min(63, !uns && (p == 7 || p == 15 || p == 31) ? p + 1 : p));
            }
            case "VALID": {
                Type x = t.get(0);
                if (!(a.get(0) instanceof Ref) || !(x.numericPic() || x.kind == Kind.DEC || x.kind == Kind.BIN && x.decimalBase && x.ord() == null))
                    throw new CompileError(line, "VALID needs a PICTURE or FIXED DECIMAL variable");
                return Type.bit(1);
            }
            case "FIXEDBIN": case "FIXEDDEC": case "FLOATBIN": case "FLOATDEC":
                return conversion(n, t.get(0), a.size() > 1 ? needConst(r, 1) : null, a.size() > 2 ? needConst(r, 2) : null, raw, line);
            case "ROUNDTOEVEN": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                if (x.kind == Kind.CPLX) throw new CompileError(line, raw + " needs a real number");
                int k = needConst(r, 1);
                if (x.kind == Kind.DEC) return Type.dec(31, Math.max(k, 0));
                return x.unpictured();
            }
            case "POPCNT": case "ICLZ": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                if (x.kind != Kind.BIN || x.binScale() != null)
                    throw new CompileError(line, raw + " needs a FIXED BINARY integer (with no scale factor)");
                // a whole FIXED DECIMAL number (such as a constant) is taken as FIXED BIN(31)
                return n.equals("ICLZ") || x.decimalBase ? Type.BIN31 : x.unpictured();
            }
            case "PRED": case "SUCC": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                if (x.kind != Kind.FLT) throw new CompileError(line, raw + " needs a REAL FLOAT value");
                return x.unpictured();
            }
            case "IFTHENELSE": {
                Type c = t.get(0);
                if (!c.isData() || c.kind == Kind.CPLX) throw new CompileError(line, raw + ": the first argument must convert to BIT");
                Type y = t.get(1), z = t.get(2);
                if (y.kind == Kind.PTR && z.kind == Kind.PTR) return Type.PTR;
                if (y.isNumeric() && z.isNumeric()) {
                    Type u = TypeRules.arith("+", TypeRules.arithOperand(y, line), TypeRules.arithOperand(z, line));
                    // the common type, not the type of their sum: no extra digit
                    if (u.kind == Kind.DEC) return Type.dec(Math.max(y.unpictured().prec, z.unpictured().prec) + Math.abs(y.unpictured().scale - z.unpictured().scale), u.scale);
                    return u;
                }
                if (y.isString() && z.isString()) return y.isBitLike() && z.isBitLike() ? Type.bit(-1) : Type.CHARVAR;
                throw new CompileError(line, raw + ": the second and third arguments must both be numbers, both strings,"
                        + " or both pointers (they are " + y + " and " + z + ")");
            }
            case "ABS": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                if (x.kind == Kind.CPLX) return Type.flt(x.cplxFixed() ? 16 : x.prec);
                return x.kind == Kind.DEC ? Type.dec(31, x.scale) : x.unpictured();
            }
            case "REAL":
            case "IMAG": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                return x.kind == Kind.CPLX ? x.partType() : x.kind == Kind.DEC ? Type.dec(31, Math.max(x.scale, 0)) : x.unpictured();
            }
            case "CONJG": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                return Type.cplxOf(x);
            }
            case "CPLX": {
                Type x = TypeRules.arithOperand(t.get(0), line), y = TypeRules.arithOperand(t.get(1), line);
                if (x.kind == Kind.CPLX || y.kind == Kind.CPLX)
                    throw new CompileError(line, raw + "(real, imaginary) needs two real values");
                return Type.cplxOf(TypeRules.arith("+", x, y));
            }
            case "SIGN":
                TypeRules.arithOperand(t.get(0), line);
                return Type.BIN31;
            case "MOD":
            case "REM":
            case "MAX":
            case "MIN": {
                Type acc = TypeRules.arithOperand(t.get(0), line);
                for (int i = 1; i < t.size(); i++)
                    acc = TypeRules.arith("+", acc, TypeRules.arithOperand(t.get(i), line));
                return acc;
            }
            case "SQRT": case "SIN": case "COS": case "TAN": case "ASIN": case "ACOS": case "SINH":
            case "COSH": case "TANH": case "EXP": case "LOG": case "LOG2": case "LOG10": case "ATANH": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                if (x.kind == Kind.CPLX) {
                    if (n.startsWith("A") || n.equals("LOG2") || n.equals("LOG10"))
                        throw new CompileError(line, raw + " of a COMPLEX value is not supported");
                    return Type.cplx(x.cplxFixed() ? 16 : x.prec, 0, false);
                }
                return flt(x);
            }
            case "ATAN": {
                Type x = flt(TypeRules.arithOperand(t.get(0), line));
                if (t.size() == 2) x = Type.flt(Math.max(x.prec, flt(TypeRules.arithOperand(t.get(1), line)).prec));
                return x;
            }
            case "FLOOR":
            case "CEIL":
            case "TRUNC": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                return x.kind == Kind.FLT ? x : Type.BIN31;
            }
            case "ROUND": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                int k = a.size() > 1 ? needConst(r, 1) : 0;
                if (x.kind == Kind.DEC) return Type.dec(31, Math.max(k, 0));
                return x;
            }
            case "FIXED":
            case "BINARY":
            case "DECIMAL": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                if (x.kind == Kind.CPLX) {
                    // FIXED(z, p, q) of a complex value is complex, with parts of that precision
                    int p = a.size() > 1 ? needConst(r, 1) : x.prec;
                    int q = a.size() > 2 ? needConst(r, 2) : 0;
                    if (n.equals("FIXED") || x.cplxFixed()) return Type.cplx(p, q, true);
                    return a.size() > 1 ? Type.cplx(p, 0, false) : x;
                }
                int p = a.size() > 1 ? needConst(r, 1) : (n.equals("DECIMAL") ? 15 : 31);
                int q = a.size() > 2 ? needConst(r, 2) : 0;
                if (!n.equals("FIXED") && x.kind == Kind.FLT && a.size() < 3) return x;
                if (q > 0) return Type.dec(Math.max(p, q), q);
                if (n.equals("DECIMAL") && x.kind == Kind.DEC && a.size() == 1) return x;
                if (p > 18) return Type.dec(p, 0);
                return n.equals("BINARY") ? Type.bin(Math.min(p, 63)) : Type.fixedDec(p);
            }
            case "FLOAT": {
                if (TypeRules.arithOperand(t.get(0), line).kind == Kind.CPLX)
                    return Type.cplx(a.size() > 1 ? Math.max(1, Math.min(17, needConst(r, 1))) : 16, 0, false);
                if (a.size() > 1) return Type.flt(Math.max(1, Math.min(17, needConst(r, 1))));
                return flt(t.get(0));
            }
            case "CHAR":
                if (a.size() > 1) return Type.chr(needConst(r, 1), false);
                return Type.CHARVAR;
            case "BIT": {
                if (a.size() > 1) return Type.bit(needConst(r, 1));
                Type x = t.get(0);
                if (x.kind == Kind.BIN) return Type.bit(x.decimalBase ? Math.min(63, (int) Math.ceil(x.prec * 3.32)) : x.prec);
                if (x.kind == Kind.DEC) return Type.bit(Math.min(63, (int) Math.ceil(Math.max(1, x.prec - Math.max(0, x.scale)) * 3.32)));
                if (x.kind == Kind.BOOL) return Type.bit(1);
                if (x.kind == Kind.BIT) return x;
                return Type.bit(-1);
            }
            case "LENGTH":
                if (!t.get(0).isString() && t.get(0).kind != Kind.BOOL)
                    throw new CompileError(line, "LENGTH needs a string argument");
                return Type.BIN31;
            case "INDEX":
            case "INDEXR":
            case "VERIFY":
                return Type.BIN31;
            case "SCRUBOUT": case "REPLACEBY2":
                for (int i = 1; i < t.size(); i++)
                    if (n.equals("SCRUBOUT") && i == 2) TypeRules.arithOperand(t.get(i), line);
                    else if (!t.get(i).isString()) throw new CompileError(line, raw + ": argument " + (i + 1) + " must be a string");
                return Type.CHARVAR;
            case "SUBTO":
                for (int i = 1; i < t.size(); i++) TypeRules.arithOperand(t.get(i), line);
                return t.get(0).isBitLike() ? Type.bit(-1) : Type.CHARVAR;
            case "VALIDDATE":
                if (a.size() > 1 && !t.get(1).isString()) throw new CompileError(line, raw + ": the pattern must be a string, such as 'YYYYMMDD'");
                if (a.size() > 2) TypeRules.arithOperand(t.get(2), line);
                return Type.bit(1);
            case "REPATTERN":
                for (int i = 1; i < Math.min(t.size(), 3); i++)
                    if (!t.get(i).isString()) throw new CompileError(line, raw + ": a pattern must be a string, such as 'YYYYMMDD'");
                if (a.size() > 3) TypeRules.arithOperand(t.get(3), line);
                return Type.CHARVAR;
            case "Y4DATE": case "Y4YEAR": case "Y4JULIAN":
                if (a.size() > 1) TypeRules.arithOperand(t.get(1), line);
                return Type.chr(n.equals("Y4DATE") ? 8 : n.equals("Y4YEAR") ? 4 : 7, false);
            case "DAYSTOSECS":
                TypeRules.arithOperand(t.get(0), line);
                return Type.FLT16;
            case "SECSTODAYS":
                TypeRules.arithOperand(t.get(0), line);
                return Type.BIN31;
            case "UTF8":
                if (a.size() > 1) TypeRules.arithOperand(t.get(1), line); // the code page: CHARACTER is Latin-1 here
                return Type.CHARVAR;
            case "RAISE2": case "LOWER2": {
                Type x = TypeRules.arithOperand(t.get(0), line);
                TypeRules.arithOperand(t.get(1), line);
                if (x.kind == Kind.CPLX) throw new CompileError(line, raw + " needs a real number");
                return x.kind == Kind.BIN && x.prec <= 31 ? Type.BIN31 : Type.bin(63);
            }
            case "MAXLENGTH": {
                Type x = t.get(0);
                if (!x.isString()) throw new CompileError(line, "MAXLENGTH needs a string argument");
                if (x.len < 0 && x.varying && a.get(0) instanceof Ast.Ref && ((Ast.Ref) a.get(0)).var != null)
                    throw new CompileError(line, "MAXLENGTH of " + ((Ast.Ref) a.get(0)).fullName()
                            + ": the maximum length of a CHAR(*) VARYING parameter is not known here");
                return Type.BIN31;
            }
            case "SUBSTR":
                for (int i = 1; i < t.size(); i++) TypeRules.arithOperand(t.get(i), line);
                return t.get(0).isBitLike() ? Type.bit(-1) : t.get(0).uchar() ? UCHARVAR : Type.CHARVAR;
            case "CHARGRAPHIC": {
                if (t.get(0).kind != Kind.CHAR || !t.get(0).wide())
                    throw new CompileError(line, "CHARGRAPHIC needs a GRAPHIC string");
                if (t.size() == 1) return Type.CHARVAR;
                TypeRules.arithOperand(t.get(1), line);
                Integer k = constInt(a.get(1));
                return k != null && k >= 0 ? Type.chr(k, false) : Type.CHARVAR;
            }
            case "TRIM": case "LTRIM": case "RTRIM": case "UPPERCASE": case "LOWERCASE": case "REVERSE":
            case "TRANSLATE": case "CENTER": case "CENTERRIGHT":
                return Type.CHARVAR;
            case "GETENV": case "PUTENV":
                if (!t.get(0).isString())
                    throw new CompileError(line, n + " needs a CHARACTER string: " + (n.equals("GETENV")
                            ? "the name of an environment variable" : "'NAME=value'"));
                return n.equals("GETENV") ? Type.CHARVAR : Type.bit(1);
            case "REPEAT":
            case "COPY":
                TypeRules.arithOperand(t.get(1), line);
                return t.get(0).isBitLike() ? Type.bit(-1) : Type.CHARVAR;
            case "LEFT":
            case "RIGHT": {
                Integer k = constInt(a.get(1));
                return k != null ? Type.chr(k, false) : Type.CHARVAR;
            }
            case "SUM":
            case "PROD": {
                Type e = t.get(0);
                switch (e.kind) {
                    case BIN: return e.u64() ? e : Type.BIN31;
                    case FLT: return e;
                    case DEC: return n.equals("SUM") ? Type.dec(31, e.scale) : Type.DECDYN;
                    case BIT: return Type.BIN31; // each element converted to FIXED BINARY (SUM of BIT(1): a count)
                    case CPLX: return e;
                    default: throw new CompileError(line, n + " needs an arithmetic (or BIT) array");
                }
            }
            case "HBOUND":
            case "LBOUND":
            case "DIM":
                if (a.size() > 1) TypeRules.arithOperand(t.get(1), line);
                return Type.BIN31;
            case "DATE": return Type.chr(6, false);
            case "TIME": return Type.chr(9, false);
            case "DATETIME":
                if (a.size() == 1) {
                    if (!t.get(0).isString()) throw new CompileError(line, "DATETIME needs a pattern such as 'YYYYMMDD'");
                    return Type.CHARVAR;
                }
                return Type.chr(17, false);
            case "DAYS": case "SECS":
                // the date may be a picture or a number too: it is converted to characters
                if (a.size() > 1 && !t.get(1).isString()) throw new CompileError(line, raw + ": the pattern must be a string, such as 'YYYYMMDD'");
                if (a.size() > 2) TypeRules.arithOperand(t.get(2), line); // the century window
                return n.equals("DAYS") ? Type.BIN31 : Type.FLT16;
            case "DAYSTODATE": case "SECSTODATE":
                TypeRules.arithOperand(t.get(0), line);
                if (a.size() > 1 && !t.get(1).isString()) throw new CompileError(line, raw + ": the pattern must be a string, such as 'YYYYMMDD'");
                return Type.CHARVAR;
            case "WEEKDAY":
                if (a.size() > 0) TypeRules.arithOperand(t.get(0), line);
                return Type.BIN31;
            case "IAND": case "IOR": case "IEOR": case "INOT": case "ISLL": case "ISRL": case "ISRA": {
                int p = 31;
                for (Type x : t) {
                    Type y = TypeRules.arithOperand(x, line);
                    if (y.kind == Kind.BIN) p = Math.max(p, y.prec);
                    else if (y.kind == Kind.DEC && y.prec > 9) p = 63;
                }
                return Type.bin(Math.min(p, 63));
            }
            case "ASCII":
                TypeRules.arithOperand(t.get(0), line);
                return Type.chr(1, false);
            case "SIND": case "COSD": case "TAND": case "ATAND":
                for (Type x : t) if (TypeRules.arithOperand(x, line).kind == Kind.CPLX) throw new CompileError(line, raw + " needs a real argument");
                return Type.FLT16;
            case "GAMMA": case "LOGGAMMA": case "ERF": case "ERFC":
                if (TypeRules.arithOperand(t.get(0), line).kind == Kind.CPLX) throw new CompileError(line, raw + " needs a real argument");
                return Type.FLT16;
            case "HUGE": case "TINY": case "EPSILON":
                TypeRules.arithOperand(t.get(0), line);
                return Type.FLT16;
            case "PROCEDURENAME": case "PLIMAINPARM$": return Type.CHARVAR;
            case "RANDOM":
                if (a.size() == 1) TypeRules.arithOperand(t.get(0), line);
                return Type.FLT16;
            case "DIVIDE": {
                TypeRules.arithOperand(t.get(0), line);
                TypeRules.arithOperand(t.get(1), line);
                int p = needConst(r, 2);
                int q = a.size() > 3 ? needConst(r, 3) : 0;
                if (q > 0) return Type.dec(Math.max(p, q), q);
                return Type.fixedDec(Math.min(p, 18));
            }
            default:
                throw new CompileError(line, "internal: unhandled built-in " + n);
        }
    }

    /** Built-ins for storage management and tasking; null for the others. */
    private static Type resolveSpecial(Resolver res, Ref r, String n, String raw, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        if (n.startsWith("JSON")) return json(res, r, n, b, ctx);
        if (n.startsWith("XML")) return xml(res, r, n, b, ctx);
        if (n.startsWith("PLISAX")) return sax(res, r, n, b, ctx);
        if (n.startsWith("PLISRT")) return sort(res, r, n, b, ctx);
        switch (n) {
            case "NULL": return Type.NULL_PTR;
            case "EMPTY": return Type.EMPTY_AREA;
            case "ONFILE":
            case "ONKEY":
            case "DATAFIELD":
                return Type.CHARVAR;
            case "LINENO":
            case "PAGENO":
            case "COUNT":
                res.resolveFile(a.get(0), b, ctx, raw);
                return Type.BIN31;
            case "SAMEKEY":
                res.resolveFile(a.get(0), b, ctx, raw);
                return Type.bit(1);
            case "FILEOPEN":
                res.resolveFile(a.get(0), b, ctx, raw);
                return Type.bit(1);
            case "FILETELL": case "FILEID":
                res.resolveFile(a.get(0), b, ctx, raw);
                return Type.bin(63);
            case "FILENEW":
                if (!a.isEmpty()) res.resolveFile(a.get(0), b, ctx, raw);
                return Type.FILE;
            case "FILEREAD": case "FILEWRITE": {
                res.resolveFile(a.get(0), b, ctx, raw);
                Type p = res.resolveExpr(a.get(1), b, ctx, false);
                if (p.kind != Kind.PTR) throw new CompileError(r.line, raw + ": argument 2 must be a POINTER (or OFFSET)");
                TypeRules.arithOperand(res.resolveExpr(a.get(2), b, ctx, false), r.line);
                return Type.bin(63);
            }
            case "FILESEEK":
                res.resolveFile(a.get(0), b, ctx, raw);
                TypeRules.arithOperand(res.resolveExpr(a.get(1), b, ctx, false), r.line);
                TypeRules.arithOperand(res.resolveExpr(a.get(2), b, ctx, false), r.line);
                return Type.BIN31;
            case "FILEDDINT": case "FILEDDTEST": case "FILEDDWORD": {
                res.resolveFile(a.get(0), b, ctx, raw);
                Type c = res.resolveExpr(a.get(1), b, ctx, false);
                if (!c.isString() || c.kind == Kind.BIT) throw new CompileError(r.line, raw + ": argument 2 must be the name of an attribute (a CHARACTER string)");
                return n.equals("FILEDDWORD") ? Type.CHARVAR : n.equals("FILEDDINT") ? Type.bin(63) : Type.BIN31;
            }
            case "UNALLOCATED":
                needPtr(res, a.get(0), raw, 1, b, ctx);
                return Type.bit(1);
            case "HEXIMAGE": case "HEXIMAGE8":
                needPtr(res, a.get(0), raw, 1, b, ctx);
                TypeRules.arithOperand(res.resolveExpr(a.get(1), b, ctx, false), line);
                if (a.size() > 2 && !res.resolveExpr(a.get(2), b, ctx, false).isString())
                    throw new CompileError(line, "HEXIMAGE: the separator must be a CHARACTER(1) value");
                return Type.CHARVAR;
            case "COMPARE":
            case "PLIMOVE":
                needPtr(res, a.get(0), raw, 1, b, ctx);
                needPtr(res, a.get(1), raw, 2, b, ctx);
                TypeRules.arithOperand(res.resolveExpr(a.get(2), b, ctx, false), line);
                return n.equals("COMPARE") ? Type.BIN31 : Type.VOID;
            case "PLIFILL":
                needPtr(res, a.get(0), raw, 1, b, ctx);
                if (!res.resolveExpr(a.get(1), b, ctx, false).isString())
                    throw new CompileError(line, "PLIFILL: the second argument is the byte to fill with, a CHARACTER(1) value");
                TypeRules.arithOperand(res.resolveExpr(a.get(2), b, ctx, false), line);
                return Type.VOID;
            case "PLIDUMP":
                for (Expr x : a)
                    if (!res.resolveExpr(x, b, ctx, false).isString())
                        throw new CompileError(line, "PLIDUMP takes character arguments: the options and a title");
                return Type.VOID;
            case "LOCATION":
            case "BITLOCATION": {
                Ref x = needVar(a.get(0), raw, line);
                Symbols.Var v = x.args == null ? res.lookupVar(x, b) : null;
                if (v == null)
                    throw new CompileError(line, raw + " needs a variable (a member of a structure), without subscripts");
                // nothing is generated for the argument: only its place in the structure is needed
                x.type = Type.VOID;
                // without IBM's mapping, a BIT string takes whole bytes, so it always starts at bit 0 of its byte
                long bits = res.bitLocationOf(v, raw, line);
                r.extra = n.equals("BITLOCATION") ? Long.valueOf(bits % 8) : Long.valueOf(bits / 8);
                return Type.BIN31;
            }
            case "ADDRDATA":
            case "ADDR": {
                if (!(a.get(0) instanceof Ref)) throw new CompileError(line, raw + " needs a variable");
                Ref x = (Ref) a.get(0);
                res.resolveRef(x, b, ctx, true, false, true);
                x.type = x.type == null ? Type.VOID : x.type;
                switch (x.kind) {
                    case SCALAR:
                    case ARRAY:
                    case ELEMENT:
                        if (!x.var.type.isData() && x.var.type.kind != Kind.PTR)
                            throw new CompileError(line, "ADDR of a " + x.var.type + " is not supported");
                        return Type.PTR;
                    case STRUCT: {
                        if (x.var.based && x.var.root == x.var && x.args == null) return Type.PTR;
                        // the structure's members, as a whole (all the elements, for an array of structures)
                        Ref whole = (Ref) Resolver.copyExpr(x);
                        whole.args = null;
                        if (x.defaultQual) whole.qualifier = null;
                        res.resolveRef(whole, b, ctx, true, false, true);
                        x.extra = res.structLeafRefs(whole, b, ctx, true);
                        return Type.PTR;
                    }
                    default:
                        throw new CompileError(line, "ADDR needs a variable");
                }
            }
            case "OMITTED":
            case "PRESENT": {
                // OMITTED(x) / PRESENT(x): x is an OPTIONAL parameter, named as a whole
                Expr x0 = a.get(0);
                Symbols.Var pv = null;
                if (x0 instanceof Ref && ((Ref) x0).args == null && ((Ref) x0).qualifier == null) {
                    Ref x = (Ref) x0;
                    res.resolveRef(x, b, ctx, true, false, true);
                    if (x.type == null) x.type = Type.VOID;
                    if (x.var != null) pv = x.var.structPtr != null ? x.var.structPtr : x.var;
                    if (pv != null && (!pv.param || pv.root != pv && pv.structOf == null)) pv = null;
                }
                if (pv == null)
                    throw new CompileError(line, raw + " needs the name of a parameter of the procedure, e.g. " + raw + "(P)");
                if (!pv.optional)
                    throw new CompileError(line, "parameter " + (pv.structOf != null ? pv.structOf.qual : pv.qual)
                            + " is not OPTIONAL, so it cannot be omitted; declare it OPTIONAL to use " + raw);
                r.extra = pv;
                return Type.BOOL;
            }
            case "ALLOCATION": {
                if (!(a.get(0) instanceof Ref)) throw new CompileError(line, "ALLOCATION needs a CONTROLLED variable");
                Ref x = (Ref) a.get(0);
                res.resolveRef(x, b, ctx, true, false, true);
                if (x.type == null) x.type = Type.VOID;
                if (x.var == null || !x.var.controlled || x.kind == RefKind.ELEMENT)
                    throw new CompileError(line, "ALLOCATION needs the name of a CONTROLLED variable");
                if (x.var.root != x.var)
                    throw new CompileError(line, "ALLOCATION needs a level-1 name; " + x.var.qual + " is part of " + x.var.root.qual);
                return Type.BIN31;
            }
            case "POINTER":
            case "OFFSET": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.kind != Kind.PTR) throw new CompileError(line, raw + " needs a pointer or offset as its first argument");
                if (a.size() > 1) {
                    Type ar = res.resolveExpr(a.get(1), b, ctx, false);
                    if (ar.kind != Kind.AREA) throw new CompileError(line, "the second argument of " + raw + " must be an AREA");
                }
                return Type.PTR;
            }
            case "COMPLETION":
            case "STATUS": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.kind != Kind.EVENT) throw new CompileError(line, raw + " needs an EVENT variable");
                return n.equals("COMPLETION") ? Type.BOOL : Type.BIN31;
            }
            case "PRIORITY": {
                if (a.isEmpty()) return Type.BIN31;
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.kind != Kind.TASK) throw new CompileError(line, "PRIORITY needs a TASK variable");
                return Type.BIN31;
            }
            default:
                return resolveMore(res, r, n, raw, b, ctx);
        }
    }

    /** the number of bits UNSPEC gives for a value of type t (for VARYING: the most it can give); -1 if not representable */
    static int unspecBits(Type t) {
        if (t.numericPic()) return 8 * pli.runtime.Pic.of(t.pic).len;
        switch (t.kind) {
            case BIN:
                if (t.decimalBase) return packedBits(t.prec);
                return t.bytes() * 8;
            case DEC: return packedBits(t.prec);
            case FLT: return t.prec <= 6 ? 32 : 64;
            case CPLX: return 128;
            case CHAR: {
                if (t.len < 0 || t.uchar() && t.varying) return -1; // UCHAR VARYING: as many bytes as its UTF-8 takes
                if (t.uchar()) return 32 * t.len; // UCHAR(n): its storage, UTF-8 in 4n bytes
                int w = t.wide() ? 16 : 8;
                return t.len * w + ((t.flags & Type.VARZ) != 0 ? w : t.varying ? 16 : 0);
            }
            case BIT: return t.len;
            case BOOL: return 1;
            case PTR: return 8 * t.bytes();
            default: return -1;
        }
    }

    static int packedBits(int prec) {
        int nd = prec % 2 == 0 ? prec + 1 : prec;
        return 4 * (nd + 1);
    }

    /** the type that ADD, MULTIPLY and PRECISION give: FLOAT(p), FIXED BINARY(p) or FIXED DECIMAL(p,q) */
    private static Type precType(Type x, int p, int q, int line) {
        if (x.kind == Kind.CPLX) throw new CompileError(line, "precision built-ins of COMPLEX values are not supported");
        if (x.kind == Kind.FLT) return Type.flt(Math.max(1, Math.min(17, p)));
        if (p < 1 || p > 63) throw new CompileError(line, "precision " + p + " is out of range");
        if (x.kind == Kind.BIN && !x.decimalBase) {
            if (q != 0) throw new CompileError(line, "FIXED BINARY with a scale factor is not supported");
            return Type.bin(p);
        }
        if (p > 31) throw new CompileError(line, "FIXED DECIMAL precision must be 1..31");
        if (q > 0) return Type.dec(Math.max(p, q), q);
        return p <= 18 ? Type.fixedDec(p) : Type.dec(p, 0);
    }

    private static void needPtr(Resolver res, Expr e, String raw, int argNo, Block b, Ctx ctx) {
        Type t = res.resolveExpr(e, b, ctx, false);
        if (t.kind != Kind.PTR) throw new CompileError(e.line, raw + ": argument " + argNo + " must be a POINTER (it is a " + t + ")");
    }

    /** the JSON built-ins: (p, n), (p, n, x) and (p, n, x, case); r.extra is the JsonArgs.Arg for x */
    private static Type json(Resolver res, Ref r, String n, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        Type p = res.resolveExpr(a.get(0), b, ctx, false);
        if (p.kind != Kind.PTR) throw new CompileError(line, n + ": the first argument must be a POINTER (to the buffer)");
        Type c = res.resolveExpr(a.get(1), b, ctx, false);
        if (!c.isNumeric()) throw new CompileError(line, n + ": the second argument must be a number (the bytes in the buffer)");
        if (a.size() > 2) {
            int nameCase = res.json.nameCase;
            if (a.size() > 3) {
                Expr y = a.get(3);
                String v = y instanceof StrLit && !((StrLit) y).bit ? ((StrLit) y).value.strip().toUpperCase(java.util.Locale.ROOT) : "";
                switch (v) {
                    case "UPPER": nameCase = JsonArgs.UPPER; break;
                    case "LOWER": nameCase = JsonArgs.LOWER; break;
                    case "ASIS": nameCase = JsonArgs.ASIS; break;
                    default: throw new CompileError(line, n + ": the fourth argument must be the constant 'LOWER', 'UPPER' or 'ASIS'");
                }
            }
            r.extra = JsonArgs.of(res, a.get(2), b, ctx, nameCase, n, line);
        }
        return Type.BIN31;
    }

    /** XMLCHAR(x, p, n): r.extra is the JsonArgs.Arg for x; XMLSCRUB(p, m, q, n) */
    private static Type xml(Resolver res, Ref r, String n, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        int first = n.equals("XMLCHAR") ? 1 : 0;
        String[] what = n.equals("XMLCHAR") ? new String[] {null, "a POINTER (to the buffer)", "a number (the bytes in the buffer)"}
                : new String[] {"a POINTER (to the buffer written)", "a number (its length in bytes)",
                        "a POINTER (to the text to scrub)", "a number (its length in bytes)"};
        for (int i = first; i < a.size(); i++) {
            Type t = res.resolveExpr(a.get(i), b, ctx, false);
            boolean ptr = what[i].startsWith("a POINTER");
            if (ptr ? t.kind != Kind.PTR : !t.isNumeric())
                throw new CompileError(line, n + ": argument " + (i + 1) + " must be " + what[i]);
        }
        if (first == 1) r.extra = JsonArgs.of(res, a.get(0), b, ctx, res.xml.nameCase, true, n, line);
        return Type.BIN31;
    }

    /** IBM's SAX events, in the order of the members of the event structure */
    static final String[] SAX_EVENTS = {"start_of_document", "version_information", "encoding_declaration",
            "standalone_declaration", "document_type_declaration", "end_of_document", "start_of_element", "attribute_name",
            "attribute_characters", "attribute_predefined_reference", "attribute_character_reference", "end_of_element",
            "start_of_CDATA_section", "end_of_CDATA_section", "content_characters", "content_predefined_reference",
            "content_character_reference", "processing_instruction", "comment", "unknown_attribute_reference",
            "unknown_content_reference", "start_of_prefix_mapping", "end_of_prefix_mapping", "exception"};

    /** the parameters of each event's procedure: P POINTER, N FIXED BIN(31), C CHARACTER(1) */
    private static String saxParams(int i) {
        switch (i) {
            case 5: return "P";
            case 9: case 15: return "PC";
            case 10: case 16: return "PN";
            case 17: return "PPNPN";
            case 23: return "PPNN";
            default: return "PPN";
        }
    }

    private static String saxPretty(String ps) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < ps.length(); i++) {
            if (i > 0) sb.append(", ");
            char c = ps.charAt(i);
            sb.append(c == 'P' ? "POINTER" : c == 'N' ? "FIXED BIN(31)" : "CHAR(1)");
        }
        return sb.append(")").toString();
    }

    /** PLISAXA(e, p, x, n [, c]) and PLISAXB(e, p, x [, c]): r.extra is the list of e's 24 ENTRY members */
    private static Type sax(Resolver res, Ref r, String n, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        if (!(a.get(0) instanceof Ref))
            throw new CompileError(line, n + ": the first argument must be the event structure (24 ENTRY members)");
        Ref x = (Ref) a.get(0);
        res.resolveRef(x, b, ctx, true, false, true);
        if (x.kind != RefKind.STRUCT)
            throw new CompileError(line, n + ": the first argument must be the event structure (24 ENTRY members), not "
                    + x.fullName());
        Symbols.Var sv = x.var;
        if (sv.dims != null && (x.args == null || x.args.size() != sv.dims.size()))
            throw new CompileError(line, n + ": " + sv.qual + " is an array of structures; give an element, such as " + sv.qual + "(1)");
        List<Ref> leaves = res.structLeafRefs(x, b, ctx, false);
        if (leaves.size() != SAX_EVENTS.length)
            throw new CompileError(line, n + ": the event structure " + sv.qual + " must have 24 ENTRY members, one for each"
                    + " event from start_of_document to exception; it has " + leaves.size() + " member(s)");
        for (int i = 0; i < leaves.size(); i++) {
            Symbols.Var v = sv.leaves.get(i);
            String ev = SAX_EVENTS[i];
            if (v.type.kind != Kind.ENTRY || v.dims != null && (sv.dims == null || v.dims.size() > sv.dims.size()))
                throw new CompileError(line, n + ": member " + (i + 1) + " of " + sv.qual + " (" + v.qual + ", for the " + ev
                        + " event) must be a scalar ENTRY");
            String want = saxParams(i);
            if (v.sig == null || !v.sig.checked) continue;
            boolean ok = v.sig.params.size() == want.length();
            for (int k = 0; ok && k < want.length(); k++) {
                Type t = v.sig.params.get(k).type;
                char c = want.charAt(k);
                ok = c == 'P' ? t.kind == Kind.PTR : c == 'N' ? t.kind == Kind.BIN : t.kind == Kind.CHAR && !t.varying;
            }
            if (!ok)
                throw new CompileError(line, n + ": member " + v.qual + " is for the " + ev + " event, so its ENTRY must take "
                        + saxPretty(want) + " and return FIXED BIN(31)");
        }
        Type t = res.resolveExpr(a.get(1), b, ctx, false);
        if (t.kind != Kind.PTR) throw new CompileError(line, n + ": argument 2 (the token passed to every event) must be a POINTER");
        int next = 3;
        if (n.equals("PLISAXA")) {
            needPtr(res, a.get(2), n + " (the XML buffer)", 3, b, ctx);
            TypeRules.arithOperand(res.resolveExpr(a.get(3), b, ctx, false), line);
            next = 4;
        } else if (!res.resolveExpr(a.get(2), b, ctx, false).isString()) {
            throw new CompileError(line, n + ": argument 3 must be the name of the file that holds the XML, a CHARACTER string");
        }
        if (a.size() > next) TypeRules.arithOperand(res.resolveExpr(a.get(next), b, ctx, false), line);
        r.extra = leaves;
        return Type.VOID;
    }

    /** what the code generator needs for PLISRTx: the E15 and E35 arguments (or null), and E35's record length */
    static final class SortArgs {
        Expr e15, e35, prefix;
        /** the length E35's CHAR(n) parameter has (the record is padded or cut to it); -1 for CHAR(*) or VARYING */
        int e35Len = -1;
    }

    /** PLISRTA(sort, record, storage, rc [, prefix, message level, technique]); B adds E15, C adds E35, D both */
    private static Type sort(Resolver res, Ref r, String n, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        char x = n.charAt(6);
        for (int i = 0; i < 2; i++)
            if (!res.resolveExpr(a.get(i), b, ctx, false).isString())
                throw new CompileError(line, n + ": argument " + (i + 1) + " must be the " + (i == 0 ? "SORT statement, such as"
                        + " ' SORT FIELDS=(1,10,CH,A) '" : "RECORD statement, such as ' RECORD TYPE=F,LENGTH=(80) '"));
        TypeRules.arithOperand(res.resolveExpr(a.get(2), b, ctx, false), line); // the storage: not used
        if (!(a.get(3) instanceof Ref)) throw new CompileError(line, n + ": argument 4 must be a FIXED BIN(31) variable for the return code");
        Ref rc = (Ref) a.get(3);
        res.resolveAssignedArg(rc, b, ctx);
        if (!rc.type.isNumeric() || rc.kind == RefKind.ARRAY)
            throw new CompileError(line, n + ": argument 4 must be a FIXED BIN(31) variable for the return code");
        SortArgs s = new SortArgs();
        int k = 4;
        if (x == 'B' || x == 'D') {
            if (a.size() <= k) throw new CompileError(line, n + " needs the E15 procedure (that gives the records) as argument " + (k + 1));
            s.e15 = a.get(k);
            Symbols.Proc p = res.resolveEntryArg(s.e15, b, ctx, n + ": argument " + (k + 1) + " (the E15 procedure)");
            if (p != null && p.checked && (!p.params.isEmpty() || !p.ret.isString()))
                throw new CompileError(line, n + ": the E15 procedure " + ((Ref) s.e15).fullName() + " gives the records to sort, so it has"
                        + " no parameters and RETURNS(CHAR(n)) or RETURNS(CHAR(n) VARYING)");
            k++;
        }
        if (x == 'C' || x == 'D') {
            if (a.size() <= k) throw new CompileError(line, n + " needs the E35 procedure (that takes the sorted records) as argument " + (k + 1));
            s.e35 = a.get(k);
            Symbols.Proc p = res.resolveEntryArg(s.e35, b, ctx, n + ": argument " + (k + 1) + " (the E35 procedure)");
            if (p != null && p.checked) {
                if (p.params.size() != 1 || !p.params.get(0).type.isString() || p.params.get(0).type.kind != Kind.CHAR)
                    throw new CompileError(line, n + ": the E35 procedure " + ((Ref) s.e35).fullName() + " takes each sorted record, so it has one CHARACTER"
                            + " parameter, such as DCL REC CHAR(80) or CHAR(*)");
                Type pt = p.params.get(0).type;
                if (pt.len >= 0 && !pt.varying) s.e35Len = pt.len;
            }
            k++;
        }
        if (a.size() > k) {
            s.prefix = a.get(k);
            if (!res.resolveExpr(s.prefix, b, ctx, false).isString())
                throw new CompileError(line, n + ": argument " + (k + 1) + " is the data set prefix, a CHARACTER string such as 'TASK'");
        }
        for (int i = k + 1; i < a.size(); i++) res.resolveExpr(a.get(i), b, ctx, false); // message level, technique: not used
        r.extra = s;
        return Type.VOID;
    }

    private static Ref needVar(Expr e, String raw, int line) {
        if (!(e instanceof Ref)) throw new CompileError(line, raw + " needs a variable");
        return (Ref) e;
    }

    private static Type.Ordinal ordOf(Type t, String raw, int line) {
        if (t.ord() == null) throw new CompileError(line, raw + " needs an ORDINAL value (it was given a " + t + ")");
        return t.ord();
    }

    /** built-ins for representation, conditions, pointers, ordinals and handles; null for the others */
    private static Type resolveMore(Resolver res, Ref r, String n, String raw, Block b, Ctx ctx) {
        List<Expr> a = r.args;
        int line = r.line;
        switch (n) {
            case "ONCODE": case "PLIRETV": case "ONCOUNT": case "ONSUBCODE": return Type.BIN31;
            case "ONWCHAR": return Type.chr(1, false, Type.WIDE);
            case "ONWSOURCE": return Type.chr(32767, true, Type.WIDE);
            case "ONCHAR": return Type.chr(1, false);
            case "ONSOURCE": case "ONLOC": return Type.CHARVAR;
            case "COLLATE": return Type.chr(256, false);
            case "PLIRETC": {
                TypeRules.arithOperand(res.resolveExpr(a.get(0), b, ctx, false), line);
                return Type.VOID;
            }
            case "PLIFREE": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.kind != Kind.PTR) throw new CompileError(line, "PLIFREE needs a HANDLE or POINTER");
                return Type.VOID;
            }
            case "UNSPEC": case "HEX": case "HEX8": {
                Ref x = a.get(0) instanceof Ref ? (Ref) a.get(0) : null;
                Type t;
                if (x != null) {
                    res.resolveRef(x, b, ctx, false, false, true);
                    t = x.kind == RefKind.STRUCT ? Type.VOID : x.type;
                    if (x.kind == RefKind.STRUCT) x.type = Type.VOID;
                } else {
                    t = res.resolveExpr(a.get(0), b, ctx, false);
                }
                if (x != null && x.kind == RefKind.STRUCT) {
                    int total = 0;
                    for (Symbols.Var leaf : x.var.leaves) {
                        if (leaf.isArray() && extraDimsOf(x, leaf) > 0)
                            throw new CompileError(line, raw + " of structure " + x.var.qual + ": member " + leaf.qual + " is an array");
                        int k = unspecBits(leaf.type);
                        if (k < 0) throw new CompileError(line, raw + " of structure " + x.var.qual + ": member " + leaf.qual
                                + " (" + leaf.type + ") has no bit representation");
                        total = leaf.type.varying || total < 0 ? -1 : total + k;
                    }
                    x.extra = res.structLeafRefs(x, b, ctx, false);
                    if (!n.equals("UNSPEC")) return hexArgs(res, r, b, ctx);
                    return Type.bit(total);
                }
                boolean starLen = (t.kind == Kind.CHAR || t.kind == Kind.BIT) && t.len < 0;
                if (unspecBits(t) < 0 && !starLen && !(t.kind == Kind.CHAR && t.uchar()))
                    throw new CompileError(line, raw + " of a " + t + " is not supported");
                if (!n.equals("UNSPEC")) return hexArgs(res, r, b, ctx);
                return Type.bit(t.varying || starLen ? -1 : unspecBits(t));
            }
            case "STRING": {
                Ref x = a.get(0) instanceof Ref ? (Ref) a.get(0) : null;
                if (x != null) {
                    res.resolveRef(x, b, ctx, true, false, true);
                    if (x.kind == RefKind.STRUCT) {
                        x.type = Type.VOID;
                        boolean bits = true, chars = true;
                        for (Symbols.Var leaf : x.var.leaves) {
                            Type lt = leaf.type;
                            if (!lt.isBitLike()) bits = false;
                            if (lt.kind != Kind.CHAR && !lt.numericPic()) chars = false;
                        }
                        if (!bits && !chars)
                            throw new CompileError(line, "STRING(" + x.var.qual + "): the members must all be CHARACTER (or"
                                    + " PICTURE), or all BIT");
                        x.extra = res.structLeafRefs(x, b, ctx, true);
                        return bits ? Type.bit(-1) : Type.CHARVAR;
                    }
                    if (x.kind == RefKind.ARRAY) {
                        if (!x.type.isString()) throw new CompileError(line, "STRING of an array needs CHARACTER or BIT elements");
                        return x.type.kind == Kind.BIT ? Type.bit(-1) : Type.CHARVAR;
                    }
                }
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.isBitLike()) return Type.bit(-1);
                if (!t.isData()) throw new CompileError(line, "STRING needs a string, an array of strings or a structure");
                return Type.CHARVAR;
            }
            case "ALL": case "ANY": {
                Type t = res.resolveExpr(a.get(0), b, ctx, true);
                if (!(a.get(0) instanceof Ref) || ((Ref) a.get(0)).kind != RefKind.ARRAY || t.kind != Kind.BIT)
                    throw new CompileError(line, raw + " needs an array of BIT strings");
                return Type.bit(t.len);
            }
            case "HIGH": case "LOW": {
                TypeRules.arithOperand(res.resolveExpr(a.get(0), b, ctx, false), line);
                Integer k = constInt(a.get(0));
                return k != null ? Type.chr(k, false) : Type.CHARVAR;
            }
            case "RANK": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.kind != Kind.CHAR) throw new CompileError(line, "RANK needs a character");
                return Type.BIN31;
            }
            case "BYTE": case "WCHARVAL": {
                TypeRules.arithOperand(res.resolveExpr(a.get(0), b, ctx, false), line);
                return n.equals("BYTE") ? Type.chr(1, false) : Type.chr(1, false, Type.WIDE);
            }
            case "WIDECHAR": case "GRAPHIC": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (!t.isData()) throw new CompileError(line, raw + " needs a value");
                int f = n.equals("WIDECHAR") ? Type.WIDE : Type.GRAPHIC;
                if (a.size() > 1) return Type.chr(needConst(r, 1), false, f);
                return Type.chr(32767, true, f);
            }
            case "STORAGE": case "CURRENTSTORAGE": {
                Ref x = needVar(a.get(0), raw, line);
                boolean so = res.sizeOnly;
                res.sizeOnly = true;
                try {
                    res.resolveRef(x, b, ctx, true, false, true);
                    if (x.kind == RefKind.STRUCT) {
                        x.type = Type.VOID;
                        x.extra = res.structLeafRefs(x, b, ctx, true);
                        @SuppressWarnings("unchecked") List<Ref> ls = (List<Ref>) x.extra;
                        for (Ref lr : ls) staticSize(lr, raw, line);
                    } else if (x.kind != RefKind.SCALAR && x.kind != RefKind.ELEMENT && x.kind != RefKind.ARRAY) {
                        throw new CompileError(line, raw + " needs a variable");
                    } else {
                        staticSize(x, raw, line);
                    }
                } finally {
                    res.sizeOnly = so;
                }
                return Type.BIN31;
            }
            case "BINARYVALUE": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.kind == Kind.PTR) return Type.bin(63);
                if (t.ord() != null) return Type.BIN31;
                TypeRules.arithOperand(t, line);
                return Type.bin(63);
            }
            case "POINTERVALUE": {
                TypeRules.arithOperand(res.resolveExpr(a.get(0), b, ctx, false), line);
                return Type.PTR;
            }
            case "POINTERADD": case "POINTERSUBTRACT": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                if (t.kind != Kind.PTR) throw new CompileError(line, raw + " needs a pointer as its first argument");
                TypeRules.arithOperand(res.resolveExpr(a.get(1), b, ctx, false), line);
                return Type.PTR;
            }
            case "POINTERDIFF": {
                for (Expr x : a)
                    if (res.resolveExpr(x, b, ctx, false).kind != Kind.PTR) throw new CompileError(line, raw + " needs two pointers");
                return Type.bin(63);
            }
            case "ORDINALNAME": {
                ordOf(res.resolveExpr(a.get(0), b, ctx, false), raw, line);
                return Type.CHARVAR;
            }
            case "ORDINALPRED": case "ORDINALSUCC": {
                Type t = res.resolveExpr(a.get(0), b, ctx, false);
                ordOf(t, raw, line);
                return t;
            }
            case "FIRST": case "LAST": {
                if (r.typeArg == null) throw new CompileError(line, raw + " needs an ordinal type: " + raw + "(:name:)");
                Type t = res.namedType(r.typeArg, b, line);
                if (t == null || t.ord() == null) throw new CompileError(line, raw + "(:" + r.typeArg + ":): not an ORDINAL type");
                r.extra = t.ord();
                return t;
            }
            case "NEW": {
                if (r.typeArg == null) throw new CompileError(line, "NEW needs a structure type: NEW(:name:)");
                r.extra = res.structTemplate(r.typeArg, b, line);
                return Type.handle(r.typeArg);
            }
            case "TALLY": {
                for (Expr x : a) if (!res.resolveExpr(x, b, ctx, false).isData()) throw new CompileError(line, "TALLY needs strings");
                return Type.BIN31;
            }
            case "SEARCH": case "SEARCHR": {
                for (int i = 0; i < 2; i++)
                    if (!res.resolveExpr(a.get(i), b, ctx, false).isData()) throw new CompileError(line, raw + " needs strings");
                if (a.size() > 2) TypeRules.arithOperand(res.resolveExpr(a.get(2), b, ctx, false), line);
                return Type.BIN31;
            }
            case "POLY": {
                Type t = res.resolveExpr(a.get(0), b, ctx, true);
                if (!(a.get(0) instanceof Ref) || ((Ref) a.get(0)).kind != RefKind.ARRAY || !t.isNumeric())
                    throw new CompileError(line, "POLY needs an arithmetic array as its first argument");
                Type u = res.resolveExpr(a.get(1), b, ctx, true);
                TypeRules.arithOperand(u, line);
                return Type.FLT16;
            }
            case "BOOL": {
                for (Expr x : a) {
                    Type t = res.resolveExpr(x, b, ctx, false);
                    if (!t.isData() || t.kind == Kind.CPLX) throw new CompileError(line, "BOOL needs bit strings");
                }
                return Type.bit(-1);
            }
            case "ADD": case "MULTIPLY": case "PRECISION": {
                int nv = n.equals("PRECISION") ? 1 : 2;
                Type acc = null;
                for (int i = 0; i < nv; i++) {
                    Type t = TypeRules.arithOperand(res.resolveExpr(a.get(i), b, ctx, false), line);
                    acc = acc == null ? t : TypeRules.arith("+", acc, t);
                }
                int p = needConst(r, nv);
                int q = a.size() > nv + 1 ? needConst(r, nv + 1) : 0;
                return precType(acc, p, q, line);
            }
            default:
                return null;
        }
    }

    private static int extraDimsOf(Ref sr, Symbols.Var leaf) {
        return (leaf.dims == null ? 0 : leaf.dims.size()) - (sr.args == null ? 0 : sr.args.size());
    }

    private static Type hexArgs(Resolver res, Ref r, Block b, Ctx ctx) {
        if (r.args.size() > 1 && !res.resolveExpr(r.args.get(1), b, ctx, false).isString())
            throw new CompileError(r.line, "the second argument of HEX is a separator character");
        return Type.CHARVAR;
    }
}
