package pli.compiler;

import java.util.Locale;

/**
 * How data is laid out in storage and records: IBM's structure mapping (--map=ibm), EBCDIC
 * characters (--ebcdic, DEFAULT(EBCDIC), CODEPAGE(n)) and hexadecimal floating point (--hexadec,
 * DEFAULT(HEXADEC)). --mainframe asks for all three. The defaults are plic's: structures without
 * padding, ASCII (Latin-1) characters and IEEE floating point.
 */
final class DataOpts {
    boolean ibmMap, hexadec;
    /** 0: ASCII; else the EBCDIC code page */
    int codePage;

    DataOpts copy() {
        DataOpts d = new DataOpts();
        d.ibmMap = ibmMap;
        d.hexadec = hexadec;
        d.codePage = codePage;
        return d;
    }

    /** a command-line option; false if it is not one of these */
    boolean option(String a) {
        switch (a) {
            case "--mainframe": ibmMap = true; hexadec = true; if (codePage == 0) codePage = 37; return true;
            case "--map=ibm": ibmMap = true; return true;
            case "--map=plic": ibmMap = false; return true;
            case "--ebcdic": if (codePage == 0) codePage = 37; return true;
            case "--ascii": codePage = 0; return true;
            case "--hexadec": hexadec = true; return true;
            case "--ieee": hexadec = false; return true;
            default:
                if (a.startsWith("--ebcdic=")) {
                    codePage = codePage(a.substring(9), "--ebcdic");
                    return true;
                }
                return false;
        }
    }

    static int codePage(String v, String what) {
        int n;
        try {
            n = Integer.parseInt(v.trim().replaceFirst("(?i)^(IBM-?|CP)", ""));
        } catch (NumberFormatException e) {
            throw new CompileError(0, what + " takes an EBCDIC code page: 37, 1140, 1047, 500 or 1148, not " + v);
        }
        if (pli.runtime.CharMap.codePage(n) == null)
            throw new CompileError(0, what + " takes an EBCDIC code page: 37, 1140, 1047, 500 or 1148, not " + v);
        return n;
    }

    /**
     * DEFAULT(EBCDIC|ASCII, HEXADEC|IEEE), CODEPAGE(n), MAP(IBM|PLIC) and MAINFRAME on the *PROCESS
     * lines before the first statement
     */
    void fromProcess(String text) {
        for (String line : text.split("\n", -1)) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String u = t.toUpperCase(Locale.ROOT);
            if (!(u.startsWith("*PROCESS") || u.startsWith("%PROCESS"))) {
                if (u.startsWith("/*")) continue;
                return;
            }
            // MAINFRAME: all three; the options for each, wherever they are on the line, override it
            if (java.util.regex.Pattern.compile("(^|[\\s,;])MAINFRAME\\b").matcher(u.substring(8)).find()) {
                ibmMap = true;
                hexadec = true;
                if (codePage == 0) codePage = 37;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b(DEFAULT|DFT)\\s*\\(([^)]*)\\)").matcher(u);
            while (m.find()) {
                for (String o : m.group(2).split("[\\s,]+")) {
                    switch (o) {
                        case "EBCDIC": if (codePage == 0) codePage = 37; break;
                        case "ASCII": codePage = 0; break;
                        case "HEXADEC": hexadec = true; break;
                        case "IEEE": hexadec = false; break;
                        default: break;
                    }
                }
            }
            // MAP(IBM): plic's own option (IBM's compilers always map structures so)
            m = java.util.regex.Pattern.compile("\\bMAP\\s*\\(\\s*(IBM|PLIC)\\s*\\)").matcher(u);
            while (m.find()) ibmMap = m.group(1).equals("IBM");
            m = java.util.regex.Pattern.compile("\\b(CODEPAGE|CP)\\s*\\(\\s*([^)]*)\\)").matcher(u);
            if (m.find() && codePage != 0) codePage = codePage(m.group(2), "CODEPAGE");
        }
    }

    /** what the program tells the runtime when it starts (RT.dataOptions); null for the defaults */
    String runtime() {
        if (codePage == 0 && !hexadec) return null;
        return (codePage != 0 ? "EBCDIC=" + codePage : "ASCII") + (hexadec ? ",HEXADEC" : "");
    }
}
