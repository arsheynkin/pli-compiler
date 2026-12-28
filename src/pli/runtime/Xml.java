package pli.runtime;

import java.nio.charset.StandardCharsets;

/**
 * IBM's XML built-ins: XMLCHAR writes a structure as XML into a buffer, and XMLSCRUB escapes
 * text for XML. XMLCHAR uses the description of the structure
 * that the JSON built-ins use (Json's shape), with the XMLATTR, XMLCONTENT and XMLOMIT flags.
 */
public final class Xml {
    private Xml() {}

    /**
     * XMLCHAR(x, p, n): the XML for structure x, written to the n bytes at p. Returns the bytes
     * written, or, if the buffer is too small, writes what fits and returns the bytes needed.
     */
    public static long xmlChar(Object p, long n, String shapeText, Object[] leaves, Object[] prefix, String name) {
        Json.Node shape = Json.shape(shapeText);
        StringBuilder sb = new StringBuilder();
        element(sb, name, shape, leaves, Json.start(leaves, prefix, shape, "XMLCHAR"));
        byte[] b = CharMap.rep.bytes(sb.toString()); // text in the program's code page
        if (n < 0) throw RT.signal("ERROR", "XMLCHAR: the buffer length is negative (" + n + ")");
        long put = Math.min(n, b.length);
        if (put > 0) Views.write(p, put == b.length ? b : java.util.Arrays.copyOf(b, (int) put), "XMLCHAR");
        return b.length;
    }

    /** <name>...</name> for a node (each element, for an array) */
    private static void element(StringBuilder sb, String name, Json.Node node, Object[] leaves, Json.Pos at) {
        if (node instanceof Json.Arr) {
            each((Json.Arr) node, 0, leaves, at, () -> element(sb, name, ((Json.Arr) node).elem, leaves, at));
            return;
        }
        sb.append('<').append(name);
        if (node instanceof Json.Leaf) {
            sb.append('>');
            text(sb, value((Json.Leaf) node, leaves, at), false);
        } else {
            Json.Obj o = (Json.Obj) node;
            for (int i = 0; i < o.members.length; i++) {
                if ((o.flags[i] & 2) == 0) continue;
                Json.Leaf l = (Json.Leaf) o.members[i];
                String v = value(l, leaves, at);
                if ((o.flags[i] & 1) != 0 && Json.omitted(l, v)) continue;
                sb.append(' ').append(o.names[i]).append("='");
                text(sb, v, true);
                sb.append('\'');
            }
            sb.append('>');
            for (int i = 0; i < o.members.length; i++) {
                int f = o.flags[i];
                if ((f & (2 | 8)) != 0) continue;
                Json.Node m = o.members[i];
                if ((f & 1) != 0 && m instanceof Json.Leaf && Json.omitted((Json.Leaf) m, value((Json.Leaf) m, leaves, at))) continue;
                if ((f & 4) != 0) content(sb, m, leaves, at);
                else element(sb, o.names[i], m, leaves, at);
            }
        }
        sb.append("</").append(name).append('>');
    }

    /** an XMLCONTENT item: its value (each element's, for an array) as text, without tags */
    private static void content(StringBuilder sb, Json.Node m, Object[] leaves, Json.Pos at) {
        if (m instanceof Json.Arr) {
            Json.Arr a = (Json.Arr) m;
            each(a, 0, leaves, at, () -> content(sb, a.elem, leaves, at));
        } else {
            text(sb, value((Json.Leaf) m, leaves, at), false);
        }
    }

    /** run body for each element of array a, in row-major order, with the subscripts in at */
    private static void each(Json.Arr a, int d, Object[] leaves, Json.Pos at, Runnable body) {
        PArr f = (PArr) leaves[a.first.index];
        int ext = f.ext[at.depth];
        for (int i = 0; i < ext; i++) {
            at.sub[at.depth++] = i;
            if (d + 1 < a.dims) each(a, d + 1, leaves, at, body);
            else body.run();
            at.depth--;
        }
    }

    /** the value as character text, blanks trimmed at both ends */
    private static String value(Json.Leaf l, Object[] leaves, Json.Pos at) {
        Object v = leaves[l.index];
        if (l.pic != null && v instanceof PArr && ((PArr) v).b != null) {
            // a numeric picture's character value is its edited form
            PArr a = (PArr) v;
            return Pic.of(l.pic).edit(a.b[Json.flat(a, at, "XMLCHAR")]).strip();
        }
        return Json.leafValue(l, leaves, at).strip();
    }

    private static void text(StringBuilder sb, String s, boolean attr) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '\'': sb.append(attr ? "&apos;" : "'"); break;
                case '"': sb.append(attr ? "&quot;" : "\""); break;
                default: sb.append(c);
            }
        }
    }

    // ------------------------------------------------------------------ XMLSCRUB

    /**
     * XMLSCRUB(p, m, q, n): the n bytes of character text at q, made safe for XML, written to the
     * m bytes at p. Returns the bytes written, the bytes needed if p is NULL, or -1 if m is too small.
     */
    public static long scrub(Object p, long m, Object q, long n) {
        byte[] in = n == 0 ? new byte[0] : Views.read(q, n, "XMLSCRUB");
        String s = CharMap.rep.chars(in, 0, in.length);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) scrubChar(sb, s.charAt(i));
        return out(p, m, CharMap.rep.bytes(sb.toString()), "XMLSCRUB");
    }

    private static void scrubChar(StringBuilder sb, char c) {
        switch (c) {
            case '"': sb.append("&quot;"); break;
            case '\'': sb.append("&apos;"); break;
            case '&': sb.append("&amp;"); break;
            case '<': sb.append("&lt;"); break;
            case '>': sb.append("&gt;"); break;
            case '\r': sb.append("&#xD;"); break;
            case '\t': case '\n': sb.append(c); break;
            default: sb.append(c < ' ' ? ' ' : c);
        }
    }

    private static long out(Object p, long m, byte[] b, String fn) {
        if (p == null) return b.length;
        if (b.length > m) return -1;
        if (b.length > 0) Views.write(p, b, fn);
        return b.length;
    }
}
