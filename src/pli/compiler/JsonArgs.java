package pli.compiler;

import pli.compiler.Ast.*;
import pli.compiler.Symbols.Block;
import pli.compiler.Symbols.Ctx;
import pli.compiler.Symbols.Var;
import pli.compiler.Type.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The JSON built-in functions at compile time: the JSON compiler option, and the description
 * (pli.runtime.Json's shape) of the variable that JSONPUTVALUE, JSONPUTMEMBER, JSONGETVALUE and
 * JSONGETMEMBER write or read.
 */
final class JsonArgs {
    private JsonArgs() {}

    /** JSON(CASE(...)): how names are written */
    static final int UPPER = 0, LOWER = 1, ASIS = 2;

    /** the JSON compiler option: CASE(UPPER | LOWER | ASIS), and plic's SKIP */
    static final class Options {
        int nameCase = UPPER;
        boolean skip;

        /** apply option text such as "CASE(ASIS),SKIP" (or "asis skip"); false if it has something else */
        boolean apply(String text) {
            String t = text.toUpperCase(Locale.ROOT).replace(" ", ",").replaceAll(",+", ",");
            for (String part : t.split(",(?![^(]*\\))")) {
                String p = part.strip();
                if (p.isEmpty()) continue;
                String c = p.startsWith("CASE(") && p.endsWith(")") ? p.substring(5, p.length() - 1).strip() : p;
                switch (c) {
                    case "UPPER": nameCase = UPPER; break;
                    case "LOWER": nameCase = LOWER; break;
                    case "ASIS": nameCase = ASIS; break;
                    case "SKIP": skip = true; break;
                    case "NOSKIP": skip = false; break;
                    default: return false;
                }
            }
            return true;
        }

        int runtimeFlags() { return skip ? 1 : 0; }
    }

    /** the JSON(...) options on the *PROCESS lines before the first statement, applied to o */
    static void fromProcess(String text, Options o) {
        fromProcess(text, o, "JSON");
    }

    /** the option named opt (JSON or XML) on the *PROCESS lines before the first statement, applied to o */
    static void fromProcess(String text, Options o, String opt) {
        for (String line : text.split("\n", -1)) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            String u = t.toUpperCase(Locale.ROOT);
            if (!(u.startsWith("*PROCESS") || u.startsWith("%PROCESS"))) return;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b" + opt + "\\s*\\(((?:[^()]|\\([^()]*\\))*)\\)").matcher(u);
            while (m.find()) o.apply(m.group(1));
        }
    }

    /** what the code generator needs for a JSONPUT or JSONGET function with a variable */
    static final class Arg {
        String shape;
        /** the elementary items: whole arrays (PArr), or scalars and elements */
        final List<Ref> leaves = new ArrayList<>();
        /** the subscripts of an element of an array of structures, or empty */
        final List<Expr> prefix = new ArrayList<>();
        /** the name, for JSONPUTMEMBER and JSONGETMEMBER */
        String name;
    }

    /** resolve x, the variable argument of fn; nameCase applies to the names written */
    static Arg of(Resolver res, Expr e, Block b, Ctx ctx, int nameCase, String fn, int line) {
        return of(res, e, b, ctx, nameCase, false, fn, line);
    }

    /** xml: for XMLCHAR (XMLNAME, XMLOMIT, XMLATTR and XMLCONTENT; x must be a structure, its first argument) */
    static Arg of(Resolver res, Expr e, Block b, Ctx ctx, int nameCase, boolean xml, String fn, int line) {
        String lang = xml ? "XML" : "JSON";
        if (!(e instanceof Ref)) throw new CompileError(line, fn + ": the " + (xml ? "first" : "third") + " argument must be "
                + (xml ? "a structure" : "a variable"));
        Ref x = (Ref) e;
        res.resolveRef(x, b, ctx, true, false, true);
        if (x.type == null) x.type = Type.VOID;
        Arg arg = new Arg();
        List<String> t = new ArrayList<>();
        switch (x.kind) {
            case STRUCT: {
                Var sv = x.var;
                if (sv.decl == null) throw new CompileError(line, fn + ": " + sv.qual + " is not a structure that can be described");
                arg.name = name(xml ? sv.xmlName : sv.jsonName, sv.name, sv.rawName, nameCase);
                int total = sv.dims == null ? 0 : sv.dims.size();
                int given = x.args == null ? 0 : x.args.size();
                if (given != 0 && given != total)
                    throw new CompileError(line, fn + ": give all " + total + " subscripts of " + sv.qual + ", or none");
                if (xml && given < total)
                    throw new CompileError(line, fn + ": " + sv.qual + " is an array of structures; give an element, such as "
                            + sv.qual + "(1)");
                Ref whole = (Ref) Resolver.copyExpr(x);
                whole.args = null;
                if (x.defaultQual) whole.qualifier = null;
                res.resolveRef(whole, b, ctx, true, false, true);
                arg.leaves.addAll(res.structLeafRefs(whole, b, ctx, true));
                if (given > 0) arg.prefix.addAll(x.args);
                if (given == 0 && total > 0) {
                    t.add("A");
                    t.add(String.valueOf(total));
                }
                struct(sv.decl, sv.qual, whole.var.leaves, nameCase, xml, t, fn, line);
                break;
            }
            case ARRAY:
            case SCALAR:
            case ELEMENT: {
                Var v = x.var;
                if (xml) throw new CompileError(line, fn + ": " + v.qual + " is not a structure; XMLCHAR writes a structure");
                if (x.kind == RefKind.ARRAY && x.args != null)
                    throw new CompileError(line, fn + ": a cross-section of an array (with *) is not supported here; give the whole array");
                arg.name = name(v.jsonName, v.name, v.rawName, nameCase);
                if (x.kind == RefKind.ARRAY) {
                    t.add("A");
                    t.add(String.valueOf(v.dims.size()));
                }
                arg.leaves.add(x);
                leaf(0, x.type, v.qual, lang, t, fn, line);
                break;
            }
            default:
                throw new CompileError(line, fn + ": the third argument must be a variable");
        }
        arg.shape = String.join("\u0000", t);
        return arg;
    }

    private static String name(String jsonName, String name, String raw, int nameCase) {
        if (jsonName != null) return jsonName;
        switch (nameCase) {
            case LOWER: return name.toLowerCase(Locale.ROOT);
            case ASIS: return raw != null ? raw : name;
            default: return name;
        }
    }

    /** a structure: O and its members (the dimensions of the structure itself are given by the caller) */
    private static void struct(DeclItem d, String qual, List<Var> leaves, int nameCase, boolean xml, List<String> t, String fn, int line) {
        String lang = xml ? "XML" : "JSON";
        if (d.attrs.union) throw new CompileError(line, fn + ": " + qual + " is a UNION, which " + lang + " cannot describe");
        t.add("O");
        t.add(String.valueOf(d.members.size()));
        for (DeclItem m : d.members) {
            boolean unnamed = m.name.startsWith("*") || m.name.startsWith("PLI$");
            if (unnamed && !(xml && m.members.isEmpty()))
                throw new CompileError(line, fn + ": " + qual + " has an unnamed " + (xml ? "substructure" : "member") + " (*), which "
                        + lang + " cannot name");
            String mq = qual + "." + m.name;
            t.add(name(xml ? m.attrs.xmlName : m.attrs.jsonName, m.name, m.rawName, nameCase));
            int flags = xml ? m.attrs.xmlFlags : m.attrs.jsonOmit ? Attrs.XML_OMIT : 0;
            if (xml) {
                // IBM leaves an unnamed elementary item (*) out of the XML
                if (unnamed) flags = 8;
                String an = m.name;
                if ((flags & Attrs.XML_ATTR) != 0 && m.dims != null && !m.dims.isEmpty())
                    throw new CompileError(line, fn + ": " + mq + " is an array, so it cannot be XMLATTR");
                if ((flags & (Attrs.XML_ATTR | Attrs.XML_CONTENT | Attrs.XML_OMIT)) != 0 && !m.members.isEmpty())
                    throw new CompileError(line, fn + ": " + mq + " is a structure, so it cannot be XMLATTR, XMLCONTENT or XMLOMIT");
                if ((flags & Attrs.XML_ATTR) != 0 && (flags & Attrs.XML_CONTENT) != 0)
                    throw new CompileError(line, fn + ": " + an + " cannot be both XMLATTR and XMLCONTENT");
            }
            t.add(String.valueOf(flags));
            if (m.dims != null && !m.dims.isEmpty()) {
                t.add("A");
                t.add(String.valueOf(m.dims.size()));
            }
            if (!m.members.isEmpty()) {
                struct(m, mq, leaves, nameCase, xml, t, fn, line);
            } else if (unnamed) {
                // not written: no value is needed
                t.addAll(List.of("L", "-1", "5", "0", "0", "0", "0", "0", "0", ""));
            } else {
                int idx = -1;
                for (int i = 0; i < leaves.size() && idx < 0; i++) if (leaves.get(i).qual.equals(mq)) idx = i;
                if (idx < 0) throw new CompileError(line, "internal: " + fn + ": no member " + mq);
                leaf(idx, leaves.get(idx).type, mq, lang, t, fn, line);
            }
        }
    }

    private static void leaf(int idx, Type ty, String what, String lang, List<String> t, String fn, int line) {
        if (ty.kind == Kind.CPLX) throw new CompileError(line, fn + ": " + what + " is COMPLEX, which " + lang + " has no form for");
        if (ty.kind == Kind.CHAR && ty.wide())
            throw new CompileError(line, fn + ": " + what + " is WIDECHAR or GRAPHIC, which " + (lang.equals("XML") ? fn : "the JSON built-ins") + " does not take");
        if (ty.kind == Kind.DEC && (ty.scale < 0 || ty.scale > ty.prec) && ty.pic == null)
            throw new CompileError(line, fn + ": " + what + " is FIXED(p,q) with q < 0 or q > p, which "
                    + (lang.equals("XML") ? fn : "the JSON built-ins") + " does not take");
        boolean ok = ty.kind == Kind.BIN || ty.kind == Kind.DEC || ty.kind == Kind.FLT || ty.kind == Kind.CHAR || ty.kind == Kind.BIT;
        if (!ok) throw new CompileError(line, fn + ": " + what + " is " + Type.an(ty) + ", not a computational value that " + lang + " can hold");
        t.add("L");
        t.add(String.valueOf(idx));
        t.add(String.valueOf(ty.arrKind()));
        t.add(String.valueOf(Math.max(ty.len, 0)));
        t.add(ty.varying ? "1" : "0");
        t.add(String.valueOf(ty.kind == Kind.DEC ? ty.scale : 0));
        t.add(String.valueOf(ty.kind == Kind.FLT || ty.kind == Kind.DEC ? ty.prec : 0));
        t.add(ty.numericPic() ? "1" : "0");
        t.add(ty.kind == Kind.BIT && ty.len == 1 && !ty.varying ? "1" : "0");
        t.add(ty.numericPic() ? ty.pic : "");
    }
}
