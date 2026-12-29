package pli.ide;

import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.Color;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Colours PL/I source in a StyledDocument: keywords, built-ins, strings, numbers, comments. */
final class PliHighlighter {
    static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "PROCEDURE", "PROC", "PACKAGE", "EXPORTS", "ATTENTION", "ATTN", "END", "DECLARE", "DCL", "IF", "THEN", "ELSE", "DO", "WHILE", "UNTIL", "TO", "BY",
            "FOREVER", "LOOP", "SELECT", "WHEN", "OTHERWISE", "OTHER", "BEGIN", "CALL", "EXEC", "RETURN", "RETURNS", "GO",
            "GOTO", "LEAVE", "ITERATE", "STOP", "EXIT", "PUT", "GET", "LIST", "EDIT", "DATA", "SKIP", "PAGE", "LINE",
            "FILE", "ON", "SIGNAL", "ASSERT", "ASSERTION", "UNREACHABLE", "REVERT", "SYSTEM", "SNAP", "OPTIONS", "MAIN", "RECURSIVE", "FIXED", "FLOAT",
            "BINARY", "BIN", "DECIMAL", "DEC", "CHARACTER", "CHAR", "BIT", "VARYING", "VAR", "PICTURE", "PIC", "DEFINED", "DEF", "POSITION", "POS", "REFER", "LIKE", "REPEAT", "COMPLEX", "CPLX", "REAL", "STATIC", "AUTOMATIC",
            "AUTO", "INITIAL", "INIT", "BUILTIN", "ENTRY", "EXTERNAL", "EXT", "ENDFILE", "ZERODIVIDE", "ZDIV",
            "CONVERSION", "CONV", "SUBSCRIPTRANGE", "SUBRG", "STRINGRANGE", "STRG", "ERROR", "CONDITION", "SYSIN",
            "SYSPRINT", "PRECISION", "PREC", "OPEN", "CLOSE", "VALUE", "COL", "COLUMN",
            // storage management
            "CONTROLLED", "CTL", "BASED", "POINTER", "PTR", "OFFSET", "AREA", "ALLOCATE", "ALLOC", "FREE", "SET", "IN",
            // tasking
            "TASK", "EVENT", "PRIORITY", "WAIT", "DELAY", "ATTACH", "DETACH", "THREAD",
            // files and external procedures
            "STREAM", "RECORD", "INPUT", "OUTPUT", "UPDATE", "PRINT", "SEQUENTIAL", "SEQL", "DIRECT", "KEYED",
            "ENVIRONMENT", "ENV", "TITLE", "LINESIZE", "PAGESIZE", "READ", "WRITE", "REWRITE", "DELETE", "INTO",
            "FROM", "KEY", "KEYTO", "KEYFROM", "STRING", "DISPLAY", "REPLY", "ENDPAGE", "UNDEFINEDFILE", "UNDF",
            "TRANSMIT", "INTERNAL", "INT", "VARIABLE", "LIMITED", "NAME",
            // types, entry points, formats, conditions and dynamic loading
            "DEFINE", "STRUCTURE", "ALIAS", "ORDINAL", "TYPE", "HANDLE", "UNION", "CELL", "ALIGNED", "UNALIGNED",
            "WIDECHAR", "WCHAR", "GRAPHIC", "VARYINGZ", "VARZ", "DEFAULT", "DFT", "RANGE", "DESCRIPTORS", "GENERIC",
            "UPTHRU", "DOWNTHRU", "FORMAT", "LOCATE", "FETCH", "RELEASE", "CHECK", "NOCHECK", "STRINGSIZE", "SIGNED",
            "UNSIGNED", "OPTIONAL", "XMLATTR", "XMLCONTENT", "XMLOMIT", "XMLNAME", "LABEL", "IGNORE", "NOZERODIVIDE", "NOZDIV", "NOCONVERSION", "NOCONV", "NOFIXEDOVERFLOW",
            "NOFOFL", "NOOVERFLOW", "NOOFL", "NOSUBSCRIPTRANGE", "NOSUBRG", "NOSTRINGRANGE", "NOSTRG", "SIZE",
            "STRINGRANGE", "STRG", "SUBSCRIPTRANGE", "SUBRG",
            // preprocessor (after %)
            "INCLUDE", "XINCLUDE", "ACTIVATE", "ACT", "DEACTIVATE", "DEACT", "NOTE", "WHILE", "PROCESS"));

    static final Set<String> BUILTINS = new HashSet<>(Arrays.asList(
            "ABS", "MOD", "REM", "MAX", "MIN", "SIGN", "SQRT", "SIN", "COS", "TAN", "ASIN", "ACOS", "ATAN", "SINH",
            "COSH", "TANH", "EXP", "LOG", "LOG2", "LOG10", "FLOOR", "CEIL", "TRUNC", "ROUND", "DIVIDE", "LENGTH",
            "SUBSTR", "INDEX", "VERIFY", "TRIM", "LTRIM", "RTRIM", "UPPERCASE", "LOWERCASE", "TRANSLATE",
            "REVERSE", "REPEAT", "COPY", "LEFT", "RIGHT", "CENTER", "CENTRE", "SUM", "PROD", "HBOUND", "LBOUND",
            "DIM", "DATE", "TIME", "DATETIME", "RANDOM", "ADDR", "NULL", "SYSNULL", "EMPTY", "ALLOCATION",
"ALLOCN", "COMPLETION", "CPLN", "STATUS", "ONFILE", "ONKEY", "LINENO", "PAGENO", "COUNT",
            "DATAFIELD", "IMAG", "CONJG", "PARMSET", "COMPILETIME", "COMPILEDATE", "COUNTER", "QUOTE",
            "ONCODE", "ONCHAR", "ONSOURCE", "ONLOC", "PLIRETC", "PLIRETV", "OMITTED", "PRESENT", "UNSPEC", "HEX", "HIGH", "LOW", "BOOL",
            "SEARCH", "SEARCHR", "TALLY", "COLLATE", "ALL", "ANY", "POLY", "ADD", "MULTIPLY", "BINARYVALUE",
            "BINVALUE", "POINTERVALUE", "PTRVALUE", "POINTERADD", "PTRADD", "POINTERSUBTRACT", "PTRSUBTRACT",
            "POINTERDIFF", "PTRDIFF", "STORAGE", "STG", "SIZE", "CURRENTSTORAGE", "CSTG", "RANK", "BYTE",
            "ORDINALNAME", "ORDINALSUCC", "ORDINALPRED", "NEW", "FIRST", "LAST", "PLIFREE",
            "DAYS", "SECS", "DAYSTODATE", "SECSTODATE", "WEEKDAY", "IAND", "IOR", "IEOR", "INOT", "ISLL", "ISRL",
            "ISRA", "ASCII", "HUGE", "TINY", "EPSILON", "PROCEDURENAME", "PROCNAME", "PLISAXA", "PLISAXB", "PLISRTA", "PLISRTB", "PLISRTC", "PLISRTD", "GETENV", "PUTENV",
            "GAMMA", "LOGGAMMA", "ERF", "ERFC", "SIND", "COSD", "TAND", "ATAND"));

    static {
        // and every built-in that code completion knows (builtins.txt: NAME|signature|description)
        try (java.io.InputStream in = PliHighlighter.class.getResourceAsStream("builtins.txt")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                    int bar = line.indexOf('|');
                    if (bar > 0 && !line.startsWith("#")) BUILTINS.add(line.substring(0, bar).trim());
                }
            }
        } catch (java.io.IOException e) {
            // the list above is enough
        }
    }

    private SimpleAttributeSet normal, keyword, builtin, string, number, comment;
    private Theme styled;

    /** the syntax colours of the current theme */
    private void styles() {
        Theme t = Theme.c();
        if (t == styled) return;
        styled = t;
        normal = style(t.editorFg, false, false);
        keyword = style(t.keyword, true, false);
        builtin = style(t.builtin, false, false);
        string = style(t.string, false, false);
        number = style(t.number, false, false);
        comment = style(t.comment, false, true);
    }

    private static SimpleAttributeSet style(Color c, boolean bold, boolean italic) {
        SimpleAttributeSet s = new SimpleAttributeSet();
        StyleConstants.setForeground(s, c);
        StyleConstants.setBold(s, bold);
        StyleConstants.setItalic(s, italic);
        return s;
    }

    private static boolean identStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '#' || c == '@' || c == '$';
    }

    void highlight(StyledDocument doc, String text) {
        styles();
        int n = text.length();
        doc.setCharacterAttributes(0, n, normal, true);
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                doc.setCharacterAttributes(i, end - i, comment, true);
                i = end;
            } else if (c == '\'' || c == '"') {
                int j = i + 1;
                while (j < n) {
                    if (text.charAt(j) == c) {
                        if (j + 1 < n && text.charAt(j + 1) == c) {
                            j += 2;
                            continue;
                        }
                        j++;
                        break;
                    }
                    if (text.charAt(j) == '\n') break;
                    j++;
                }
                if (j < n && "BbXx".indexOf(text.charAt(j)) >= 0 && (j + 1 >= n || !Character.isLetterOrDigit(text.charAt(j + 1)))) j++;
                doc.setCharacterAttributes(i, j - i, string, true);
                i = j;
            } else if (identStart(c)) {
                int j = i;
                while (j < n && (identStart(text.charAt(j)) || Character.isDigit(text.charAt(j)))) j++;
                String w = text.substring(i, j).toUpperCase();
                if (KEYWORDS.contains(w)) doc.setCharacterAttributes(i, j - i, keyword, true);
                else if (BUILTINS.contains(w)) doc.setCharacterAttributes(i, j - i, builtin, true);
                i = j;
            } else if (Character.isDigit(c)) {
                int j = i;
                while (j < n && (Character.isDigit(text.charAt(j)) || text.charAt(j) == '.'
                        || ((text.charAt(j) == 'E' || text.charAt(j) == 'e') && j + 1 < n
                        && (Character.isDigit(text.charAt(j + 1)) || text.charAt(j + 1) == '-' || text.charAt(j + 1) == '+'))
                        || ((text.charAt(j) == '-' || text.charAt(j) == '+') && j > i
                        && (text.charAt(j - 1) == 'E' || text.charAt(j - 1) == 'e')))) j++;
                doc.setCharacterAttributes(i, j - i, number, true);
                i = j;
            } else {
                i++;
            }
        }
    }
}
