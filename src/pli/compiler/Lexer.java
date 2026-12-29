package pli.compiler;

import java.util.ArrayList;
import java.util.List;

/** Converts PL/I source text into tokens. Identifiers and keywords are upper-cased. */
final class Lexer {
    /** EXEC: an EXEC SQL (or CICS, DLI) statement: text is the kind, a newline, and the statement's text up to its ';' */
    enum T { IDENT, NUMBER, STRING, BITSTRING, WSTRING, USTRING, OP, EXEC, EOF }

    static final class Token {
        final T type;
        final String text;
        final int line;
        /** a name as it was written (text is in upper case), for JSON(CASE(ASIS)) */
        String raw;

        Token(T type, String text, int line) {
            this.type = type;
            this.text = text;
            this.line = line;
        }

        Token(T type, String text, int line, String raw) {
            this(type, text, line);
            this.raw = raw;
        }

        boolean is(String s) {
            return (type == T.OP || type == T.IDENT) && text.equals(s);
        }

        @Override
        public String toString() {
            switch (type) {
                case EOF: return "end of file";
                case STRING: return "'" + text + "'";
                case WSTRING: return "'" + text + "'W";
                case USTRING: return "'" + text + "'U";
                case BITSTRING: return "'" + text + "'B";
                default: return "'" + text + "'";
            }
        }
    }

    private final String src;
    private int pos = 0;
    private int line = 1;
    private final List<Token> out = new ArrayList<>();

    Lexer(String src) {
        this.src = src;
    }

    /** text whose first line is line startLine of the source (code the compiler makes for EXEC SQL) */
    Lexer(String src, int startLine) {
        this.src = src;
        this.line = startLine;
    }

    static boolean identStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '#' || c == '@' || c == '$';
    }

    static boolean identPart(char c) {
        return identStart(c) || Character.isDigit(c);
    }

    private char peek(int k) {
        int p = pos + k;
        return p < src.length() ? src.charAt(p) : '\0';
    }

    List<Token> run() {
        while (true) {
            skipSpaceAndComments();
            if (pos >= src.length()) break;
            char c = src.charAt(pos);
            int startLine = line;
            if (identStart(c)) {
                int s = pos;
                while (pos < src.length() && identPart(src.charAt(pos))) pos++;
                String word = src.substring(s, pos).toUpperCase();
                if (word.equals("EXEC") && execStatement()) continue;
                out.add(new Token(T.IDENT, word, startLine, src.substring(s, pos)));
            } else if (Character.isDigit(c) || (c == '.' && Character.isDigit(peek(1)))) {
                lexNumber();
            } else if (c == '\'' || c == '"') {
                lexString(c);
            } else {
                lexOp();
            }
        }
        out.add(new Token(T.EOF, "", line));
        return out;
    }

    /**
     * After the word EXEC: EXEC SQL, EXEC CICS or EXEC DLI starts a statement in another language, which
     * runs to the next ';' that is not in a string or a comment. It becomes one EXEC token.
     */
    private boolean execStatement() {
        int p = pos;
        while (p < src.length() && (src.charAt(p) == ' ' || src.charAt(p) == '\t' || src.charAt(p) == '\n' || src.charAt(p) == '\r')) p++;
        int w = p;
        while (p < src.length() && identPart(src.charAt(p))) p++;
        String kind = src.substring(w, p).toUpperCase();
        if (p == w || !(kind.equals("SQL") || kind.equals("CICS") || kind.equals("DLI"))) return false;
        int startLine = line;
        for (int i = pos; i < p; i++) if (src.charAt(i) == '\n') line++;
        int from = p;
        while (true) {
            if (p >= src.length()) throw new CompileError(startLine, "EXEC " + kind + " statement has no ';' at its end");
            char c = src.charAt(p);
            if (c == ';') break;
            if (c == '\n') line++;
            if (c == '\'' || c == '"') {
                p++;
                while (p < src.length() && src.charAt(p) != c) {
                    if (src.charAt(p) == '\n') line++;
                    p++;
                }
            } else if (c == '-' && p + 1 < src.length() && src.charAt(p + 1) == '-') {
                while (p < src.length() && src.charAt(p) != '\n') p++;
                continue;
            } else if (c == '/' && p + 1 < src.length() && src.charAt(p + 1) == '*') {
                p += 2;
                while (p + 1 < src.length() && !(src.charAt(p) == '*' && src.charAt(p + 1) == '/')) {
                    if (src.charAt(p) == '\n') line++;
                    p++;
                }
                p++;
            }
            p++;
        }
        out.add(new Token(T.EXEC, kind + "\n" + src.substring(from, p), startLine));
        pos = p + 1;
        return true;
    }

    private void skipSpaceAndComments() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '\n') {
                line++;
                pos++;
                if (atProcessLine()) skipLine();
            } else if (Character.isWhitespace(c)) {
                pos++;
            } else if (c == '/' && peek(1) == '*') {
                int startLine = line;
                pos += 2;
                while (pos < src.length() && !(src.charAt(pos) == '*' && peek(1) == '/')) {
                    if (src.charAt(pos) == '\n') line++;
                    pos++;
                }
                if (pos >= src.length()) throw new CompileError(startLine, "unterminated comment");
                pos += 2;
            } else if (pos == 0 && atProcessLine()) {
                skipLine();
            } else {
                break;
            }
        }
    }

    /** *PROCESS and %PROCESS compiler-option lines are ignored. */
    private boolean atProcessLine() {
        int p = pos;
        while (p < src.length() && (src.charAt(p) == ' ' || src.charAt(p) == '\t')) p++;
        if (p >= src.length()) return false;
        char c = src.charAt(p);
        if (c != '*' && c != '%') return false;
        return src.regionMatches(true, p + 1, "PROCESS", 0, 7);
    }

    private void skipLine() {
        while (pos < src.length() && src.charAt(pos) != '\n') pos++;
    }

    private void lexNumber() {
        int s = pos;
        while (Character.isDigit(peek(0))) pos++;
        if (peek(0) == '.' && peek(1) != '.') {
            pos++;
            while (Character.isDigit(peek(0))) pos++;
        }
        boolean otherExp = false;
        if ("EeDdQq".indexOf(peek(0)) >= 0
                && (Character.isDigit(peek(1)) || ((peek(1) == '+' || peek(1) == '-') && Character.isDigit(peek(2))))) {
            // 1.5E3; also 1.5D3 and 1.5Q3 (double and extended precision): the same here
            otherExp = "Ee".indexOf(peek(0)) < 0;
            pos += 2;
            while (Character.isDigit(peek(0))) pos++;
        }
        if ((peek(0) == 'I' || peek(0) == 'i') && !identPart(peek(1))) {
            // an imaginary constant: 2I, 1.5I, 3E2I
            pos++;
            out.add(new Token(T.NUMBER, src.substring(s, pos - 1) + "I", line));
            return;
        }
        if ((peek(0) == 'S' || peek(0) == 's') && src.regionMatches(true, pos, "SUB", 0, 3) && !identPart(peek(3))
                && src.substring(s, pos).matches("\\d+")) {
            // iSUB in the base of a DEFINED array: 1SUB is the first subscript of the defined item
            pos += 3;
            out.add(new Token(T.IDENT, src.substring(s, pos).toUpperCase(), line));
            return;
        }
        if ((peek(0) == 'B' || peek(0) == 'b') && !identPart(peek(1)) && src.substring(s, pos).matches("[01]+")) {
            // 1011B: a FIXED BINARY constant (its precision: the number of digits)
            String bits = src.substring(s, pos);
            pos++;
            if (bits.length() > 63) throw new CompileError(line, "binary constant " + bits + "B has more than 63 digits");
            out.add(new Token(T.NUMBER, Long.parseLong(bits, 2) + "#S" + bits.length(), line));
            return;
        }
        if ((peek(0) == 'B' || peek(0) == 'b') && !identPart(peek(1)) && src.substring(s, pos).matches("[01]*\\.[01]*")) {
            // 10.1B: a scaled FIXED BINARY constant, FIXED BIN(p,q) with q the digits after the point; its
            // value is an exact decimal (2.5), as plic keeps scaled binary values
            String t = src.substring(s, pos);
            pos++;
            int dot = t.indexOf('.');
            String bits = t.substring(0, dot) + t.substring(dot + 1);
            int q = t.length() - dot - 1;
            if (bits.isEmpty()) throw new CompileError(line, "binary constant " + t + "B has no digits");
            if (bits.length() > 63) throw new CompileError(line, "binary constant " + t + "B has more than 63 digits");
            java.math.BigDecimal v = new java.math.BigDecimal(new java.math.BigInteger(bits, 2))
                    .divide(java.math.BigDecimal.valueOf(2).pow(q));
            out.add(new Token(T.NUMBER, v.setScale(q).toPlainString() + "#B" + bits.length() + "," + q, line));
            return;
        }
        if (identStart(peek(0))) {
            throw new CompileError(line, "unsupported numeric constant suffix '" + peek(0) + "' after " + src.substring(s, pos));
        }
        String num = src.substring(s, pos).toUpperCase();
        if (otherExp) num = num.replace('D', 'E').replace('Q', 'E');
        out.add(new Token(T.NUMBER, num, line));
    }

    private void lexString(char q) {
        int startLine = line;
        pos++;
        StringBuilder sb = new StringBuilder();
        while (true) {
            if (pos >= src.length()) throw new CompileError(startLine, "unterminated string constant");
            char c = src.charAt(pos);
            if (c == q) {
                if (peek(1) == q) {
                    sb.append(q);
                    pos += 2;
                    continue;
                }
                pos++;
                break;
            }
            if (c == '\n') line++;
            sb.append(c);
            pos++;
        }
        char suf = Character.toUpperCase(peek(0));
        char suf2 = Character.toUpperCase(peek(1));
        if (suf == 'B' && (suf2 == '1' || suf2 == '2' || suf2 == '3' || suf2 == '4' || suf2 == 'X') && !identPart(peek(2))) {
            // 'text'B1 .. B4, 'text'BX: bits written 1 to 4 to a digit (BX: hexadecimal, as B4)
            pos += 2;
            int w = suf2 == 'X' ? 4 : suf2 - '0';
            StringBuilder bits = new StringBuilder();
            for (char d : sb.toString().replace("_", "").toCharArray()) {
                int v = Character.digit(d, 16);
                if (v < 0 || v >= 1 << w)
                    throw new CompileError(startLine, "invalid digit '" + d + "' in bit string constant '" + sb + "'B" + suf2);
                for (int k = w - 1; k >= 0; k--) bits.append((v >> k & 1) == 1 ? '1' : '0');
            }
            out.add(new Token(T.BITSTRING, bits.toString(), startLine));
        } else if (suf == 'B' && !identPart(peek(1))) {
            pos++;
            String bits = sb.toString();
            for (char b : bits.toCharArray())
                if (b != '0' && b != '1') throw new CompileError(startLine, "invalid bit string constant '" + bits + "'B");
            out.add(new Token(T.BITSTRING, bits, startLine));
        } else if ((suf == 'W' || suf == 'G') && (!identPart(peek(1))
                || (Character.toUpperCase(peek(1)) == 'X' && !identPart(peek(2))))) {
            // 'text'W, 'text'G: WIDECHAR / GRAPHIC; '0041'WX, '0041'GX: the same in hexadecimal (4 digits a character)
            boolean hx = Character.toUpperCase(peek(1)) == 'X';
            pos += hx ? 2 : 1;
            String t = sb.toString();
            if (hx) {
                t = t.replace("_", ""); // '0041_0042'WX
                if (t.length() % 4 != 0) throw new CompileError(startLine, "a WX string needs 4 hexadecimal digits per character");
                StringBuilder r = new StringBuilder();
                try {
                    for (int i = 0; i < t.length(); i += 4) r.append((char) Integer.parseInt(t.substring(i, i + 4), 16));
                } catch (NumberFormatException e) {
                    throw new CompileError(startLine, "invalid hexadecimal string '" + t + "'WX");
                }
                t = r.toString();
            }
            out.add(new Token(T.WSTRING, t, startLine));
        } else if (suf == 'U' && (!identPart(peek(1)) || (Character.toUpperCase(peek(1)) == 'X' && !identPart(peek(2))))) {
            // 'text'U: UCHAR; 'C3_84'UX: the same as UTF-8 in hexadecimal
            boolean hx = Character.toUpperCase(peek(1)) == 'X';
            pos += hx ? 2 : 1;
            String t = sb.toString();
            if (hx) {
                String h = t.replace("_", "");
                if (h.length() % 2 != 0 || !h.matches("[0-9A-Fa-f]*"))
                    throw new CompileError(startLine, "a UX string needs 2 hexadecimal digits per byte ('" + t + "'UX)");
                byte[] b = new byte[h.length() / 2];
                for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
                try {
                    t = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(b)).toString();
                } catch (java.nio.charset.CharacterCodingException e) {
                    throw new CompileError(startLine, "'" + h + "'UX is not valid UTF-8");
                }
            }
            out.add(new Token(T.USTRING, t, startLine));
        } else if (suf == 'X' && (suf2 == 'N' || suf2 == 'U') && !identPart(peek(2))) {
            // 'FF'XN, 'FF'XU: a signed or unsigned FIXED BINARY integer, 4 bits a digit
            pos += 2;
            String hex = sb.toString().replace("_", "");
            if (hex.isEmpty() || !hex.matches("[0-9A-Fa-f]*"))
                throw new CompileError(startLine, "invalid hexadecimal integer '" + sb + "'X" + suf2);
            int bits = hex.length() * 4;
            if (bits > 64) throw new CompileError(startLine, "'" + sb + "'X" + suf2 + " has more than 16 hexadecimal digits");
            long v = Long.parseUnsignedLong(hex, 16);
            if (suf2 == 'N') {
                if (bits < 64) v = v << (64 - bits) >> (64 - bits); // the sign is the leftmost bit
                out.add(new Token(T.NUMBER, v + "#S" + Math.min(63, bits - 1), startLine));
            } else {
                out.add(new Token(T.NUMBER, v + "#U" + (v < 0 ? 64 : Math.min(63, bits)), startLine));
            }
        } else if (suf == 'X' && !identPart(peek(1))) {
            pos++;
            String hex = sb.toString().replace("_", ""); // 'C1_C2'X
            if (hex.length() % 2 != 0) throw new CompileError(startLine, "hex string must have an even number of digits");
            if (!hex.matches("[0-9A-Fa-f]*")) throw new CompileError(startLine, "invalid hexadecimal string '" + sb + "'X");
            StringBuilder r = new StringBuilder();
            pli.runtime.CharMap cm = CODE_PAGE.get();
            for (int i = 0; i < hex.length(); i += 2) r.append(cm.toChar(Integer.parseInt(hex.substring(i, i + 2), 16)));
            out.add(new Token(T.STRING, r.toString(), startLine));
        } else {
            out.add(new Token(T.STRING, sb.toString(), startLine));
        }
    }

    /** the code page of 'C1'X: the bytes stand for its characters (DEFAULT(EBCDIC): 'C1'X is 'A') */
    static final ThreadLocal<pli.runtime.CharMap> CODE_PAGE = ThreadLocal.withInitial(() -> pli.runtime.CharMap.ASCII);

    private static final String[] OPS = {
        "||=", "**", "||", "^=", "<=", ">=", "^<", "^>", "<>", "+=", "-=", "*=", "/=", "->", "=>", "!!",
        "+", "-", "*", "/", "=", "<", ">", "(", ")", ",", ";", ":", ".", "&", "|", "^", "%", "!"
    };

    private void lexOp() {
        char c = src.charAt(pos);
        // normalise the various NOT signs to ^
        if (c == '¬' || c == '~') {
            c = '^';
        }
        String rest = c + src.substring(pos + 1, Math.min(src.length(), pos + 3));
        for (String op : OPS) {
            if (rest.startsWith(op)) {
                pos += op.length();
                String t = op;
                if (t.equals("<>")) t = "^=";
                else if (t.equals("!!")) t = "||";
                else if (t.equals("!")) t = "|";
                out.add(new Token(T.OP, t, line));
                return;
            }
        }
        throw new CompileError(line, "unexpected character '" + c + "'");
    }
}
