package pli.runtime;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * IBM's SAX-style XML parser: PLISAXA (a document in a buffer) and PLISAXB (in a file). The parser
 * calls the procedures of an event structure (24 ENTRY values) as it reads the document, passing
 * pointers into the document itself, and IBM's exception codes for what is not well-formed.
 *
 * <p>The document is single-byte text (ASCII, Latin-1, or UTF-8 read byte by byte): the code page
 * and any encoding declaration are not checked. The parser is not validating: a DTD is passed to
 * document_type_declaration and otherwise not read.
 */
public final class Sax {
    /** the events, in the order of the members of the event structure */
    private static final int START_DOC = 0, VERSION = 1, ENCODING = 2, STANDALONE = 3, DOCTYPE = 4, END_DOC = 5,
            START_ELEM = 6, ATTR_NAME = 7, ATTR_CHARS = 8, ATTR_PREDEF = 9, ATTR_CHARREF = 10, END_ELEM = 11,
            START_CDATA = 12, END_CDATA = 13, CONTENT = 14, CONTENT_PREDEF = 15, CONTENT_CHARREF = 16, PI = 17,
            COMMENT = 18, ATTR_UNKNOWN = 19, CONTENT_UNKNOWN = 20, EXCEPTION = 23;

    private static final String[] NAMES = {"start_of_document", "version_information", "encoding_declaration",
            "standalone_declaration", "document_type_declaration", "end_of_document", "start_of_element", "attribute_name",
            "attribute_characters", "attribute_predefined_reference", "attribute_character_reference", "end_of_element",
            "start_of_CDATA_section", "end_of_CDATA_section", "content_characters", "content_predefined_reference",
            "content_character_reference", "processing_instruction", "comment", "unknown_attribute_reference",
            "unknown_content_reference", "start_of_prefix_mapping", "end_of_prefix_mapping", "exception"};

    /** parsing ends: an event returned a non-zero code, or an exception that cannot be continued */
    private static final class Stop extends RuntimeException {
        Stop() { super(null, null, false, false); }
    }

    private final Object[] events;
    private final Object token;
    private final Object base;
    private final byte[] d;
    private final int n;
    private final String fn;
    private int pos;
    /** inside the root element: what an end of the document or a stray '<' means */
    private boolean inRoot, afterRoot;

    private Sax(Object[] events, Object token, Object base, byte[] d, String fn) {
        this.events = events;
        this.token = token;
        this.base = base;
        this.d = d;
        this.n = d.length;
        this.fn = fn;
    }

    /** PLISAXA(e, p, x, n [, c]): the n bytes at x; codepage -1 when c is not given */
    public static void saxa(Object[] events, Object token, Object x, long n, long codepage) {
        if (n < 0) throw RT.signal("ERROR", "PLISAXA: the length of the XML is negative (" + n + ")");
        byte[] doc = CharMap.translate(Views.read(x, n, "PLISAXA"), CharMap.rep, CharMap.ASCII);
        new Sax(events, token, x, doc, "PLISAXA").run();
    }

    /** PLISAXB(e, p, x [, c]): the file named x */
    public static void saxb(Object[] events, Object token, String file, long codepage) {
        String name = file.strip();
        byte[] doc;
        try {
            doc = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(name));
        } catch (java.io.IOException | java.nio.file.InvalidPathException e) {
            throw RT.signal("ERROR", "PLISAXB: cannot read the file '" + name + "' ("
                    + (e instanceof java.nio.file.NoSuchFileException ? "it does not exist" : e.getMessage()) + ")");
        }
        // the document, in storage of its own that the events' pointers refer to
        Object cell = new String[] {new String(doc, StandardCharsets.ISO_8859_1)};
        Object p = new Ptr(cell, 0, 1, 0, "C" + doc.length);
        new Sax(events, token, p, doc, "PLISAXB").run();
    }

    // ------------------------------------------------------------------ calling the events

    private Object at(int off) {
        return off == 0 ? base : Ptrs.add(base, off);
    }

    private void fire(int ev, Object... args) {
        Object e = events[ev];
        if (e == null) return; // an event with no procedure is passed over
        Object[] cells = new Object[args.length + 1];
        cells[0] = new Object[] {token};
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof Integer) cells[i + 1] = new long[] {(Integer) a};
            else if (a instanceof String) cells[i + 1] = new String[] {(String) a};
            else cells[i + 1] = new Object[] {a};
        }
        Object r = RT.callEntry(e, cells, "the " + NAMES[ev] + " event of " + fn);
        if (r instanceof Number && ((Number) r).longValue() != 0) throw new Stop();
    }

    /** an event with the text of length len at off */
    private void text(int ev, int off, int len) {
        fire(ev, at(off), len);
    }

    /** a continuable exception: parsing goes on if the event returns 0 */
    private void warn(int code, int off) {
        fire(EXCEPTION, at(0), off, code);
    }

    /** an exception that ends parsing */
    private Stop fatal(int code, int off) {
        fire(EXCEPTION, at(0), Math.min(off, n), code);
        return new Stop();
    }

    // ------------------------------------------------------------------ characters

    private int ch(int i) {
        return i < n ? d[i] & 0xFF : -1;
    }

    private boolean is(String s) {
        if (pos + s.length() > n) return false;
        for (int i = 0; i < s.length(); i++) if (d[pos + i] != s.charAt(i)) return false;
        return true;
    }

    private static boolean ws(int c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static boolean nameStart(int c) {
        return c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c == '_' || c == ':' || c >= 0xC0 && c != 0xD7 && c != 0xF7;
    }

    private static boolean nameChar(int c) {
        return nameStart(c) || c >= '0' && c <= '9' || c == '.' || c == '-' || c == 0xB7;
    }

    /** a character XML does not allow in a document */
    private static boolean bad(int c) {
        return c >= 0 && c < 0x20 && c != '\t' && c != '\n' && c != '\r';
    }

    private static boolean legal(long v) {
        return v == 0x9 || v == 0xA || v == 0xD || v >= 0x20 && v <= 0xD7FF || v >= 0xE000 && v <= 0xFFFD
                || v >= 0x10000 && v <= 0x10FFFF;
    }

    private boolean skipWs() {
        int from = pos;
        while (ws(ch(pos))) pos++;
        return pos > from;
    }

    /** the name at pos (pos is at a name start character); returns its start */
    private int name() {
        int from = pos;
        while (nameChar(ch(pos))) pos++;
        return from;
    }

    private String str(int from, int to) {
        return new String(d, from, to - from, StandardCharsets.ISO_8859_1);
    }

    // ------------------------------------------------------------------ the document

    private void run() {
        try {
            text(START_DOC, 0, n);
            if (is("<?xml") && (ws(ch(pos + 5)) || ch(pos + 5) == '?')) xmlDecl();
            boolean doctype = false;
            // before the root element
            while (true) {
                skipWs();
                if (pos >= n) throw fatal(102, pos);
                if (ch(pos) == '<') {
                    if (is("<!--")) comment();
                    else if (is("<?")) pi();
                    else if (is("<!DOCTYPE")) {
                        if (doctype) throw fatal(123, pos);
                        doctype = true;
                        doctypeDecl();
                    } else if (is("<!")) throw fatal(122, pos);
                    else break;
                } else {
                    stray();
                }
            }
            inRoot = true;
            element();
            inRoot = false;
            afterRoot = true;
            // after the root element
            while (true) {
                skipWs();
                if (pos >= n) break;
                if (is("<!--")) comment();
                else if (is("<?")) pi();
                else if (is("<!DOCTYPE")) throw fatal(159, pos);
                else if (ch(pos) == '<') throw fatal(160, pos);
                else stray();
            }
            fire(END_DOC);
        } catch (Stop s) {
            // parsing ended early
        }
    }

    /** a character outside the root element that is not white space: exception 1, then the character as content */
    private void stray() {
        warn(1, pos);
        text(CONTENT, pos, 1);
        pos++;
    }

    /** <?xml version="1.0" encoding="..." standalone="yes"?> */
    private void xmlDecl() {
        pos += 5;
        skipWs();
        if (pos >= n) throw fatal(103, pos);
        if (!is("version")) throw fatal(142, pos);
        pos += 7;
        declValue(VERSION, 143, 144, 145, 146, 104);
        boolean sp = skipWs();
        if (is("encoding")) {
            if (!sp) throw fatal(146, pos);
            pos += 8;
            declValue(ENCODING, 148, 149, 150, 151, 106);
            sp = skipWs();
        } else if (sp && nameStart(ch(pos)) && !is("standalone")) {
            throw fatal(147, pos);
        }
        if (is("standalone")) {
            if (!sp) throw fatal(151, pos);
            pos += 10;
            declValue(STANDALONE, 153, 154, 156, 157, 108);
            skipWs();
        } else if (nameStart(ch(pos))) {
            throw fatal(152, pos);
        }
        if (pos >= n) throw fatal(101, pos);
        if (!is("?>")) throw fatal(158, pos);
        pos += 2;
    }

    /** = "value" of the XML declaration, then its event; the exception codes for what can be wrong */
    private void declValue(int ev, int noEq, int noQuote, int badChar, int after, int eof) {
        skipWs();
        if (pos >= n) throw fatal(eof, pos);
        if (ch(pos) != '=') throw fatal(noEq, pos);
        pos++;
        skipWs();
        if (pos >= n) throw fatal(eof, pos);
        int q = ch(pos);
        if (q != '"' && q != '\'') throw fatal(noQuote, pos);
        int from = ++pos;
        while (pos < n && ch(pos) != q) {
            int c = ch(pos);
            if (!(nameChar(c) && c < 0x80)) throw fatal(badChar, pos);
            pos++;
        }
        if (pos >= n) throw fatal(eof, pos);
        String v = str(from, pos);
        if (ev == ENCODING && !(v.length() > 0 && (v.charAt(0) >= 'A' && v.charAt(0) <= 'Z' || v.charAt(0) >= 'a' && v.charAt(0) <= 'z')))
            warn(15, from);
        if (ev == STANDALONE && !v.equals("yes") && !v.equals("no")) throw fatal(155, from);
        text(ev, from, pos - from);
        pos++;
        int c = ch(pos);
        if (c >= 0 && !ws(c) && c != '?') throw fatal(after, pos);
    }

    /** <!DOCTYPE ...>: the whole declaration, with its internal subset */
    private void doctypeDecl() {
        int from = pos;
        pos += 9;
        int depth = 0;
        while (true) {
            int c = ch(pos);
            if (c < 0) throw fatal(102, pos);
            if (c == '"' || c == '\'') {
                pos++;
                while (pos < n && ch(pos) != c) pos++;
                if (pos >= n) throw fatal(102, pos);
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == '>' && depth <= 0) {
                pos++;
                break;
            }
            pos++;
        }
        text(DOCTYPE, from, pos - from);
    }

    /** <!-- ... --> */
    private void comment() {
        pos += 4;
        int from = pos;
        while (true) {
            if (pos >= n) throw fatal(inRoot ? 118 : afterRoot ? 121 : 102, pos);
            int c = ch(pos);
            if (c == '-' && ch(pos + 1) == '-') {
                if (ch(pos + 2) == '>') {
                    text(COMMENT, from, pos - from);
                    pos += 3;
                } else {
                    warn(10, pos);
                    text(COMMENT, from, pos - from);
                    pos += 2;
                }
                return;
            }
            if (bad(c)) warn(9, pos);
            pos++;
        }
    }

    /** <?target data?> */
    private void pi() {
        pos += 2;
        if (pos >= n) throw fatal(inRoot ? 116 : afterRoot ? 121 : 102, pos);
        if (!nameStart(ch(pos))) throw fatal(138, pos);
        int t = name(), tl = pos - t;
        if (tl == 3 && str(t, pos).equalsIgnoreCase("xml")) warn(12, t);
        int from = pos;
        if (!is("?>")) {
            if (pos >= n) throw fatal(inRoot ? 116 : 140, pos);
            if (!ws(ch(pos))) throw fatal(139, pos);
            skipWs();
            from = pos;
            while (!is("?>")) {
                if (pos >= n) throw fatal(inRoot ? 116 : 140, pos);
                if (bad(ch(pos))) warn(11, pos);
                pos++;
            }
        }
        fire(PI, at(t), tl, at(from), pos - from);
        pos += 2;
    }

    /** the root element and everything in it */
    private void element() {
        List<String> open = new ArrayList<>();
        if (startTag(open, true)) return;
        int run = -1; // the start of content characters not yet passed to an event
        while (true) {
            int c = ch(pos);
            if (c < 0) {
                run = flush(CONTENT, run);
                throw fatal(115, pos);
            }
            if (c == '<') {
                run = flush(CONTENT, run);
                if (is("</")) {
                    pos += 2;
                    if (pos >= n) throw fatal(114, pos);
                    if (!nameStart(ch(pos))) throw fatal(133, pos);
                    int s = name(), len = pos - s;
                    skipWs();
                    if (pos >= n) throw fatal(114, pos);
                    if (ch(pos) != '>') throw fatal(134, pos);
                    if (!str(s, s + len).equals(open.get(open.size() - 1))) warn(5, s);
                    text(END_ELEM, s, len);
                    pos++;
                    open.remove(open.size() - 1);
                    if (open.isEmpty()) return;
                } else if (is("<!--")) {
                    comment();
                } else if (is("<![CDATA[")) {
                    cdata();
                } else if (is("<!")) {
                    if (pos + 2 >= n) throw fatal(117, pos);
                    throw fatal(136, pos);
                } else if (is("<?")) {
                    pi();
                } else if (nameStart(ch(pos + 1))) {
                    startTag(open, false);
                } else if (pos + 1 >= n) {
                    throw fatal(114, pos + 1);
                } else {
                    warn(7, pos);
                    text(CONTENT, pos, 2);
                    pos += 2;
                }
            } else if (c == '&') {
                run = flush(CONTENT, run);
                reference(false);
            } else if (c == ']' && is("]]>")) {
                run = flush(CONTENT, run);
                warn(8, pos);
                text(CONTENT, pos, 3);
                pos += 3;
            } else {
                if (bad(c)) warn(6, pos);
                if (run < 0) run = pos;
                pos++;
            }
        }
    }

    /** the characters from run to pos as one event; returns -1 (nothing pending) */
    private int flush(int ev, int run) {
        if (run >= 0 && pos > run) text(ev, run, pos - run);
        return -1;
    }

    /** <name attr="value" ...> or <name .../>: pos is at '<'. Returns whether the tag was empty. */
    private boolean startTag(List<String> open, boolean root) {
        pos++;
        if (pos >= n) throw fatal(root ? 113 : 114, pos);
        if (!nameStart(ch(pos))) throw fatal(root ? 124 : 135, pos);
        int s = name(), len = pos - s;
        if (pos >= n) throw fatal(root ? 113 : 114, pos);
        text(START_ELEM, s, len);
        Set<String> seen = new HashSet<>();
        boolean first = true;
        while (true) {
            boolean sp = skipWs();
            if (pos >= n) throw fatal(first ? 114 : 109, pos);
            int c = ch(pos);
            if (c == '>') {
                pos++;
                open.add(str(s, s + len));
                return false;
            }
            if (c == '/') {
                if (pos + 1 >= n) throw fatal(112, pos);
                if (ch(pos + 1) != '>') throw fatal(132, pos);
                text(END_ELEM, s, len);
                pos += 2;
                return open.isEmpty();
            }
            if (!sp) throw fatal(first ? 126 : 131, pos);
            if (!nameStart(c)) throw fatal(first ? 125 : 130, pos);
            int a = name(), al = pos - a;
            if (pos >= n) throw fatal(109, pos);
            if (!seen.add(str(a, a + al))) warn(3, a);
            text(ATTR_NAME, a, al);
            skipWs();
            if (pos >= n) throw fatal(109, pos);
            if (ch(pos) != '=') throw fatal(127, pos);
            pos++;
            skipWs();
            if (pos >= n) throw fatal(110, pos);
            int q = ch(pos);
            if (q != '"' && q != '\'') throw fatal(128, pos);
            pos++;
            int run = -1;
            while (true) {
                int v = ch(pos);
                if (v < 0) throw fatal(110, pos);
                if (v == q) break;
                if (v == '<') {
                    run = flush(ATTR_CHARS, run);
                    warn(4, pos);
                    text(ATTR_CHARS, pos, 1);
                    pos++;
                } else if (v == '&') {
                    run = flush(ATTR_CHARS, run);
                    reference(true);
                } else {
                    if (bad(v)) warn(18, pos);
                    if (run < 0) run = pos;
                    pos++;
                }
            }
            flush(ATTR_CHARS, run);
            pos++;
            first = false;
        }
    }

    /** <![CDATA[ ... ]]> */
    private void cdata() {
        text(START_CDATA, pos, 9);
        pos += 9;
        int from = pos;
        while (!is("]]>")) {
            if (pos >= n) throw fatal(119, pos);
            if (bad(ch(pos))) warn(6, pos);
            pos++;
        }
        if (pos > from) text(CONTENT, from, pos - from);
        text(END_CDATA, pos, 3);
        pos += 3;
    }

    /** &name; &#ddd; or &#xhh; in an attribute value or in content: pos is at '&' */
    private void reference(boolean attr) {
        int eof = attr ? 111 : 120;
        int chars = attr ? ATTR_CHARS : CONTENT;
        pos++;
        if (pos >= n) throw fatal(eof, pos);
        if (ch(pos) == '#') {
            pos++;
            boolean hex = ch(pos) == 'x';
            if (hex) pos++;
            long v = 0;
            boolean any = false;
            while (true) {
                int c = ch(pos);
                if (c < 0) throw fatal(eof, pos);
                if (c == ';' && any) break;
                int digit = c >= '0' && c <= '9' ? c - '0' : !hex ? -1 : c >= 'a' && c <= 'f' ? c - 'a' + 10
                        : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
                if (digit < 0) {
                    warn(hex ? 13 : 14, pos);
                    text(chars, pos, 1);
                } else {
                    v = Math.min(v * (hex ? 16 : 10) + digit, 0x7FFFFFFFL);
                    any = true;
                }
                pos++;
            }
            pos++;
            if (!legal(v)) warn(16, pos - 1);
            fire(attr ? ATTR_CHARREF : CONTENT_CHARREF, (int) v);
            return;
        }
        if (!nameStart(ch(pos))) throw fatal(141, pos);
        int s = name();
        while (ch(pos) != ';') {
            if (pos >= n) throw fatal(eof, pos);
            warn(17, pos);
            pos++;
        }
        String nm = str(s, pos);
        pos++;
        String c;
        switch (nm) {
            case "amp": c = "&"; break;
            case "apos": c = "'"; break;
            case "gt": c = ">"; break;
            case "lt": c = "<"; break;
            case "quot": c = "\""; break;
            default: c = null;
        }
        if (c != null) fire(attr ? ATTR_PREDEF : CONTENT_PREDEF, c);
        else text(attr ? ATTR_UNKNOWN : CONTENT_UNKNOWN, s, pos - 1 - s);
    }
}
