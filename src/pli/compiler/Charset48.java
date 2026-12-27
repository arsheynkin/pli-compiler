package pli.compiler;

import java.util.Locale;
import java.util.Map;

/**
 * The 48-character set of the first PL/I compilers, for card punches and printers without
 * > < ¬ | & : ; %. A program written in it spells the operators as reserved words and two
 * characters:
 *
 * <pre>
 *   GT >    GE >=    LT <    LE <=    NE ¬=    NG ¬>    NL ¬<
 *   NOT ¬   AND &    OR |    CAT ||   PT ->
 *   ..  :   ,.  ;   (not when a digit follows: ,.5 is a comma and .5)   //  %
 * </pre>
 *
 * As in IBM's PL/I (F) compiler, whose 48-character preprocessor ran before anything else,
 * the source is converted to the 60-character set before the preprocessor sees it, and
 * comments and strings are left alone. In it the operator words are reserved: they cannot be
 * names. Each replacement is padded with blanks to its length, so that columns do not move.
 *
 * <p>It is chosen with the option --charset=48, or with CHARSET(48) on a *PROCESS line at the
 * start of the source (PL/I (F) took it as the compiler option CHARSET(48) or CS(48)).
 * Programs in the 48-character set may also use the 60-character symbols.
 */
final class Charset48 {
    private Charset48() {}

    private static final Map<String, String> WORDS = Map.ofEntries(
            Map.entry("GT", ">"), Map.entry("GE", ">="), Map.entry("LT", "<"), Map.entry("LE", "<="),
            Map.entry("NE", "¬="), Map.entry("NG", "¬>"), Map.entry("NL", "¬<"),
            Map.entry("NOT", "¬"), Map.entry("AND", "&"), Map.entry("OR", "|"), Map.entry("CAT", "||"),
            Map.entry("PT", "->"));

    /** the source asks for the 48-character set: CHARSET(48) or CS(48) on a *PROCESS line before its first statement */
    static boolean requested(String text) {
        for (String line : text.split("\n", -1)) {
            String t = line.strip().toUpperCase(Locale.ROOT);
            if (t.isEmpty()) continue;
            if (!(t.startsWith("*PROCESS") || t.startsWith("%PROCESS"))) return false;
            if (t.replace(" ", "").matches(".*[ (,](CHARSET|CS)\\(48\\b.*|.*PROCESS(CHARSET|CS)\\(48\\b.*")) return true;
        }
        return false;
    }

    /** the source in the 60-character set: same length, and the same lines and columns */
    static String convert(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            char d = i + 1 < n ? s.charAt(i + 1) : 0;
            if (c == '/' && d == '*') { // a comment: as it is
                int end = s.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                out.append(s, i, end);
                i = end;
            } else if (c == '\'' || c == '"') { // a string: as it is ('' inside is two strings, which is the same)
                int end = s.indexOf(c, i + 1);
                end = end < 0 ? n : end + 1;
                out.append(s, i, end);
                i = end;
            } else if (c == '.' && d == '.') {
                out.append(": ");
                i += 2;
            } else if (c == ',' && d == '.' && !(i + 2 < n && Character.isDigit(s.charAt(i + 2)))) {
                out.append("; ");
                i += 2;
            } else if (c == '/' && d == '/') {
                out.append("% ");
                i += 2;
            } else if (Character.isLetterOrDigit(c) || c == '_' || c == '#' || c == '@' || c == '$') {
                int end = i;
                while (end < n && isNameChar(s.charAt(end))) end++;
                String word = s.substring(i, end);
                String sym = Character.isDigit(c) ? null : WORDS.get(word.toUpperCase(Locale.ROOT));
                if (sym == null) out.append(word);
                else out.append(sym).append(" ".repeat(word.length() - sym.length()));
                i = end;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** an error in a converted source: the symbols it quotes are given their 48-character words too */
    static CompileError explain(CompileError e) {
        String m = e.getMessage();
        String to = m;
        for (Map.Entry<String, String> w : WORDS.entrySet())
            to = to.replace("'" + w.getValue() + "'", "'" + w.getValue() + "' (" + w.getKey() + ")");
        if (to.equals(m)) return e;
        CompileError x = new CompileError(e.file, e.line, to);
        x.setStackTrace(e.getStackTrace());
        return x;
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '#' || c == '@' || c == '$';
    }
}
