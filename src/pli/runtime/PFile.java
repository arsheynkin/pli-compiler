package pli.runtime;

import java.io.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A PL/I file: a file constant (or the value of a FILE variable) and, while it is open, its
 * connection to a data set.
 *
 * <p>STREAM files are text, in UTF-8. RECORD files have one of three organizations, chosen with
 * the ENVIRONMENT attribute:
 * <ul>
 *   <li>CONSECUTIVE (the default): records in sequence; lines of text, or fixed-length records
 *       with ENV(F RECSIZE(n));</li>
 *   <li>REGIONAL(1): fixed-length records addressed by region number (KEY(0) is the first);</li>
 *   <li>REGIONAL(2) and (3): records with recorded keys, placed by region number (the source key's last 8
 *       characters); a READ by key searches from that region on (REGIONAL(2)) or in it (REGIONAL(3));</li>
 *   <li>INDEXED (or VSAM): records with character-string keys, read sequentially in key order.</li>
 * </ul>
 */
public final class PFile {
    static final int STREAM = 1, RECORD = 2, INPUT = 4, OUTPUT = 8, UPDATE = 16, PRINT = 32,
            SEQUENTIAL = 64, DIRECT = 128, KEYED = 256;
    static final String[] ATTR_NAMES = {"STREAM", "RECORD", "INPUT", "OUTPUT", "UPDATE", "PRINT",
            "SEQUENTIAL", "DIRECT", "KEYED"};

    static final AtomicInteger IDS = new AtomicInteger();
    static final int CONSECUTIVE = 0, REGIONAL = 1, INDEXED = 2;

    final int id = IDS.incrementAndGet();
    final String name;
    /** declared attributes */
    int declared;
    String env = "";

    // ----------------------------------------------------------- open state
    boolean open;
    int attrs;
    String title;
    Path path;
    /** SYSIN or SYSPRINT */
    final boolean console;
    /** open on the terminal (SYSIN / SYSPRINT without a TITLE) */
    boolean term;
    boolean isString;
    int linesize = 120, pagesize = 60;
    boolean pagesizeGiven;
    /** items transmitted by the last GET or PUT (COUNT built-in) */
    long count;

    // ---------------------------------------------------------- stream output
    Writer w;
    StringBuilder sbuf;
    int col;
    int line = 1, page = 1;
    boolean anyOutput;
    boolean skipAbsorb;
    boolean endpageRaised;
    // edit-directed state of the current GET/PUT EDIT
    String[] fmt;
    int fpos;
    boolean fmtHasData;

    // ----------------------------------------------------------- stream input
    Reader r;
    int peekc = -2;
    int icol;

    // ------------------------------------------------------------- record I/O
    int org = CONSECUTIVE;
    boolean fixed;
    int recsize = -1;
    /** the TCP connection of a tcp:// file, or null */
    Net.Conn net;
    /** options from a TITLE('/file,option,...'), read as ENVIRONMENT options */
    String titleEnv = "";
    /** APPEND(Y) in such a TITLE: OUTPUT extends the file */
    boolean append;
    private static final java.util.regex.Pattern TITLE_FORM = java.util.regex.Pattern.compile(
            "/([^,]+),\\s*((?i:TYPE|RECSIZE|LRECL|APPEND|CHARSET|LRMSKIP|PROMPT|DELAY|DELIMIT|RECCOUNT|ORGANIZATION|ASA|PUTPAGE|SHARE|KEYLENGTH|KEYLOC|BUFSIZE|FILESYS|LOCKING|BLKSIZE)\\b.*)");
    InputStream rin;
    OutputStream rout;
    RandomAccessFile raf;
    /** CONSECUTIVE text UPDATE: the records, written back at CLOSE */
    List<byte[]> recs;
    int recPos;
    /** INDEXED: the records by key, written back at CLOSE */
    TreeMap<String, byte[]> index;
    String lastKey;
    long lastRegion = -1;
    boolean dirty;
    boolean hasLast;
    /**
     * TYPE(LLZZ), TYPE(LL), TYPE(VARMS), TYPE(VARLS): records with a length prefix, as files from z/OS
     * have them (IBM's workstation PL/I has the same options); 0 for text lines or fixed-length records
     */
    int prefix;
    static final int LLZZ = 1, VARMS = 2, VARLS = 3, LL = 4;
    /** CHARSET(ASIS|ASCII|EBCDIC) of the file, or null if none was given */
    String charset;

    /** DEFAULT(HEXADEC): FLOAT values are held in IBM's hexadecimal floating point, not IEEE */
    static volatile boolean hexadec;
    /** the end of the file gives null from READ, without ENDFILE (the sort's SORTIN) */
    boolean quietEnd;
    /** a RECORD file with ENVIRONMENT(TYPE(U)): bytes, read and written by FILEREAD and FILEWRITE (in raf) */
    boolean typeU;

    PFile(String name, boolean console) {
        this.name = name;
        this.console = console;
    }

    @Override
    public String toString() { return name; }

    static String attrText(int a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ATTR_NAMES.length; i++) {
            if ((a & (1 << i)) != 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(ATTR_NAMES[i]);
            }
        }
        return sb.toString();
    }

    static int parseAttrs(String s) {
        int a = 0;
        if (s == null) return 0;
        for (String t : s.trim().split("\\s+")) {
            for (int i = 0; i < ATTR_NAMES.length; i++) if (ATTR_NAMES[i].equals(t)) a |= 1 << i;
        }
        return a;
    }

    String condKey(String cond) { return cond + ":" + id; }

    boolean is(int a) { return (attrs & a) != 0; }

    // =================================================================== OPEN

    /** Complete a set of attributes with the ones they imply, and the defaults. Null if they conflict. */
    static String complete(int[] ap) {
        int a = ap[0];
        if ((a & PRINT) != 0) a |= STREAM | OUTPUT;
        if ((a & (DIRECT | KEYED | UPDATE | SEQUENTIAL)) != 0) a |= RECORD;
        if ((a & DIRECT) != 0) a |= KEYED;
        if ((a & STREAM) != 0 && (a & RECORD) != 0) return "STREAM conflicts with RECORD";
        if ((a & RECORD) == 0) a |= STREAM;
        int dirs = Integer.bitCount(a & (INPUT | OUTPUT | UPDATE));
        if (dirs > 1) return "only one of INPUT, OUTPUT and UPDATE can be given";
        if (dirs == 0) a |= INPUT;
        if ((a & PRINT) != 0 && (a & INPUT) != 0) return "PRINT conflicts with INPUT";
        if ((a & STREAM) != 0 && (a & UPDATE) != 0) return "a STREAM file cannot be UPDATE";
        if ((a & DIRECT) != 0 && (a & SEQUENTIAL) != 0) return "DIRECT conflicts with SEQUENTIAL";
        if ((a & RECORD) != 0 && (a & DIRECT) == 0) a |= SEQUENTIAL;
        ap[0] = a;
        return null;
    }

    /**
     * Open the file. opts: attributes given in the OPEN statement (or implied by the statement
     * that opens it implicitly). Raises UNDEFINEDFILE if it cannot be opened.
     */
    synchronized void open(int opts, String titleOpt, long ls, long ps) {
        if (open) return;
        int[] ap = {declared | opts};
        String bad = complete(ap);
        String t = titleOpt != null ? titleOpt.trim() : defaultTitle();
        title = t;
        path = null;
        if (bad == null && name.equals("SYSPRINT") && titleOpt == null) ap[0] |= PRINT;
        if (bad != null) {
            undefined(bad);
            return;
        }
        attrs = ap[0];
        title = t;
        linesize = ls > 0 ? (int) ls : 120;
        pagesizeGiven = ps > 0;
        pagesize = ps > 0 ? (int) ps : 60;
        col = 0;
        line = 1;
        page = 1;
        anyOutput = false;
        endpageRaised = false;
        peekc = -2;
        rawPeek = -2;
        icol = 0;
        hasLast = false;
        lastKey = null;
        lastRegion = -1;
        dirty = false;
        count = 0;
        try {
            if (console && titleOpt == null) {
                if (name.equals("SYSIN") ? !is(INPUT) : !is(OUTPUT)) {
                    undefined(name + " can only be opened for " + (name.equals("SYSIN") ? "INPUT" : "OUTPUT"));
                    return;
                }
                if (is(RECORD)) {
                    // records from standard input, or to standard output (a line each)
                    parseEnv();
                    if (org != CONSECUTIVE || is(DIRECT)) {
                        undefined(name + " can be a RECORD file only with SEQUENTIAL access");
                        return;
                    }
                    if (name.equals("SYSIN")) rin = RT.stdinBytes();
                    else rout = RT.out;
                    term = true;
                    open = true;
                    RT.opened(this);
                    return;
                }
                if (name.equals("SYSIN")) r = RT.stdin();
                term = true;
                open = true;
                RT.opened(this);
                return;
            }
            term = false;
            titleEnv = "";
            append = false;
            java.util.regex.Matcher tm = TITLE_FORM.matcher(t);
            if (tm.matches()) {
                // TITLE('/filespec,dd_option,...') (IBM PL/I for Windows, AIX): the file, then its options;
                // APPEND(Y) is the default there
                t = tm.group(1).trim();
                titleEnv = tm.group(2);
                append = true;
                java.util.regex.Matcher am = java.util.regex.Pattern.compile("(?i)APPEND\\s*\\(\\s*([YN])\\s*\\)").matcher(titleEnv);
                if (am.find()) append = am.group(1).equalsIgnoreCase("Y");
            }
            if (Net.isNet(t)) {
                if (ls <= 0) linesize = 1_000_000; // lines are not split
                openNet(t);
            } else {
                path = Paths.get(t);
                if (titleOpt == null && !(RTX.env("DD_" + name) != null && !RTX.env("DD_" + name).isEmpty())
                        && !is(OUTPUT) && !Files.exists(path) && Files.exists(Paths.get(name)))
                    path = Paths.get(name); // no TITLE: the file named as the file is ('CUSTFILE'), when there is no 'custfile'
                if (is(STREAM)) openStream();
                else openRecord();
            }
            open = true;
        } catch (IOException | RuntimeException e) {
            if (e instanceof PLIError) throw (PLIError) e;
            undefined(describe(e));
        }
        if (open) RT.opened(this);
    }

    String defaultTitle() {
        String dd = RTX.env("DD_" + name);
        if (dd != null && !dd.isEmpty()) return dd;
        return name.toLowerCase(Locale.ROOT);
    }

    static String describe(Exception e) {
        if (e instanceof FileNotFoundException || e instanceof java.nio.file.NoSuchFileException) {
            String m = e.getMessage();
            return m != null && (m.contains("(") || m.startsWith("file not found")) ? m : "file not found: " + m;
        }
        if (e instanceof java.nio.file.AccessDeniedException) return "permission denied: " + e.getMessage();
        return e.getMessage() != null ? e.getMessage() : e.toString();
    }

    private void undefined(String why) {
        RT.fileCondition("UNDEFINEDFILE", this, null, "cannot open file " + name
                + (title != null || path != null ? " (TITLE '" + (path != null ? path : title) + "')" : "") + ": " + why);
    }

    /** TITLE('tcp://host:port'), TITLE('tcp://:port'), TITLE('http://...'): see Net */
    private void openNet(String t) throws IOException {
        boolean http = !t.regionMatches(true, 0, "tcp://", 0, 6);
        if (is(UPDATE) || is(DIRECT) || is(KEYED))
            throw new IOException("a network file can be only SEQUENTIAL INPUT or OUTPUT"
                    + " (to read and write, open two files with the same tcp:// title)");
        if (http && !is(INPUT)) throw new IOException("an http:// file can only be INPUT: it reads the body of a GET request");
        if (is(RECORD)) {
            parseEnv();
            if (org != CONSECUTIVE) throw new IOException("a network file must be CONSECUTIVE");
        }
        InputStream in = null;
        OutputStream out = null;
        if (http) {
            in = Net.http(t);
        } else {
            net = Net.tcp(t, is(OUTPUT));
            if (is(OUTPUT)) out = net.out();
            else in = net.in();
        }
        if (is(STREAM)) {
            if (in != null) r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            else w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        } else {
            rin = in;
            rout = out;
        }
    }

    private OutputStream outStream() throws IOException {
        if (append) return Files.newOutputStream(path, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        return Files.newOutputStream(path);
    }

    private void openStream() throws IOException {
        // CHARSET(EBCDIC): the text is EBCDIC, as a file from z/OS (the code page of DEFAULT(EBCDIC), else 037)
        parseEnv();
        CharMap ebcdic = "EBCDIC".equals(charset) ? (CharMap.rep.ascii() ? CharMap.EBCDIC037 : CharMap.rep) : null;
        if (is(INPUT)) {
            if (!Files.exists(path)) throw new FileNotFoundException("file not found: " + path);
            InputStream in = Files.newInputStream(path);
            r = new BufferedReader(ebcdic != null ? ebcdic.reader(in) : new InputStreamReader(in, StandardCharsets.UTF_8));
        } else {
            w = new BufferedWriter(ebcdic != null ? ebcdic.writer(outStream()) : new OutputStreamWriter(outStream(), StandardCharsets.UTF_8));
        }
    }

    private void parseEnv() {
        org = CONSECUTIVE;
        regional = 0;
        fixed = false;
        recsize = -1;
        prefix = 0;
        typeU = false;
        charset = null;
        String e = ((env == null ? "" : env) + " " + titleEnv).toUpperCase(Locale.ROOT);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([A-Z0-9]+)\\s*(\\(([^)]*)\\))?").matcher(e);
        while (m.find()) {
            String k = m.group(1), v = m.group(3) == null ? "" : m.group(3).trim();
            switch (k) {
                case "F": case "FB": case "FS": case "FBS": fixed = true; break;
                case "V": case "VB": case "VS": case "VBS": case "U": fixed = false; break;
                case "TYPE":
                    fixed = v.equals("FIXED");
                    typeU = v.equals("U");
                    switch (v) {
                        case "LLZZ": prefix = LLZZ; break;
                        case "VARMS": prefix = VARMS; break;
                        case "VARLS": prefix = VARLS; break;
                        case "LL": prefix = LL; break;
                        case "FIXED": case "CRLF": case "LF": case "TEXT": case "CRLFEOF": case "U": case "": break;
                        default: throw RT.signal("UNDEFINEDFILE", "file " + name + ": TYPE(" + v + ") is not supported"
                                + " (CRLF, LF, TEXT, FIXED, LLZZ, LL, VARMS and VARLS are)");
                    }
                    break;
                case "CHARSET":
                    if (!v.equals("ASIS") && !v.equals("ASCII") && !v.equals("EBCDIC"))
                        throw RT.signal("UNDEFINEDFILE", "file " + name + ": CHARSET(" + v + ") must be ASIS, ASCII or EBCDIC");
                    charset = v;
                    break;
                case "RECSIZE": case "LRECL":
                    try {
                        recsize = Integer.parseInt(v);
                    } catch (NumberFormatException x) {
                        throw RT.signal("UNDEFINEDFILE", "bad RECSIZE(" + v + ") for file " + name);
                    }
                    break;
                case "REGIONAL":
                    if (v.equals("2") || v.equals("3")) {
                        // REGIONAL(2) / (3): records with recorded keys, kept in region order
                        org = INDEXED;
                        regional = Integer.parseInt(v);
                        break;
                    }
                    if (!v.isEmpty() && !v.equals("1"))
                        throw RT.signal("UNDEFINEDFILE", "file " + name + ": REGIONAL(" + v + ") is not a REGIONAL organization (use 1, 2 or 3)");
                    org = REGIONAL;
                    fixed = true;
                    break;
                case "INDEXED": case "VSAM": org = INDEXED; break;
                case "CONSECUTIVE": org = CONSECUTIVE; break;
                default: break; // BLKSIZE, KEYLENGTH, BUFFERS, ...: no effect here
            }
        }
    }

    private void openRecord() throws IOException {
        parseEnv();
        if (is(DIRECT) && org == CONSECUTIVE)
            throw new IOException("DIRECT access needs ENVIRONMENT(REGIONAL(1)) or ENVIRONMENT(INDEXED)");
        boolean exists = Files.exists(path);
        if ((is(INPUT) || is(UPDATE)) && !exists && !(is(UPDATE) && org != CONSECUTIVE))
            throw new FileNotFoundException("file not found: " + path);
        if (typeU && org == CONSECUTIVE) {
            // TYPE(U): the file's bytes, at a position FILESEEK moves and FILETELL gives
            raf = new RandomAccessFile(path.toFile(), is(INPUT) ? "r" : "rw");
            if (is(OUTPUT)) {
                if (append) raf.seek(raf.length());
                else raf.setLength(0);
            }
            return;
        }
        switch (org) {
            case CONSECUTIVE:
                if (is(INPUT)) rin = new BufferedInputStream(Files.newInputStream(path));
                else if (is(OUTPUT)) rout = new BufferedOutputStream(outStream());
                else if (fixed) raf = new RandomAccessFile(path.toFile(), "rw");
                else {
                    recs = new ArrayList<>();
                    try (InputStream in = new BufferedInputStream(Files.newInputStream(path))) {
                        byte[] b;
                        while ((b = prefix != 0 ? readPrefixed(in) : readLine(in)) != null) recs.add(b);
                    }
                    recPos = 0;
                }
                break;
            case REGIONAL:
                raf = new RandomAccessFile(path.toFile(), is(INPUT) ? "r" : "rw");
                if (is(OUTPUT)) raf.setLength(0);
                lastRegion = -1;
                break;
            default:
                index = new TreeMap<>();
                if (exists && !is(OUTPUT)) loadIndex();
                dirty = is(OUTPUT);
        }
    }

    // ================================================================== CLOSE

    synchronized void close() {
        if (!open) return;
        flushLocate();
        open = false;
        try {
            if (w != null) {
                if (col > 0) w.write('\n');
                w.close();
            }
            if (term && name.equals("SYSPRINT")) {
                if (col > 0) RT.out.print('\n');
                RT.out.flush();
            }
            if (r != null && !term) r.close();
            if (rin != null && !term) rin.close();
            if (rout != null) {
                if (term) rout.flush();
                else rout.close();
            }
            if (raf != null) raf.close();
            if (recs != null && dirty) {
                try (OutputStream o = new BufferedOutputStream(Files.newOutputStream(path))) {
                    for (byte[] b : recs) {
                        if (prefix != 0) {
                            writePrefix(o, b.length);
                            o.write(b);
                            continue;
                        }
                        o.write(b);
                        o.write('\n');
                    }
                }
            }
            if (index != null && dirty) saveIndex();
        } catch (IOException e) {
            transmit(e);
        } finally {
            if (net != null) {
                net.release(is(OUTPUT));
                net = null;
            }
            w = null;
            if (!term) r = null;
            rin = null;
            rout = null;
            raf = null;
            recs = null;
            index = null;
            col = 0;
            RT.closed(this);
        }
    }

    void flush() {
        try {
            if (w != null) w.flush();
        } catch (IOException e) {
            // reported when the file is closed
        }
    }

    private void transmit(IOException e) {
        RT.fileCondition("TRANSMIT", this, null, "I/O error on file " + name + ": " + describe(e));
    }

    // ============================================================ stream output

    void need(int a, String stmt) {
        if (!is(a)) throw RT.signal("ERROR", stmt + " is not allowed on file " + name + ", which is open as "
                + attrText(attrs));
    }

    /** inside PUT EDIT: an item that passes the end of the line continues on the next one */
    private boolean editing;

    void emit(String s) {
        if (s.isEmpty()) return;
        if (editing && !isString && linesize > 0 && linesize < Integer.MAX_VALUE && s.indexOf('\n') < 0) {
            while (col + s.length() > linesize) {
                int room = linesize - col;
                if (room > 0) {
                    emitRaw(s.substring(0, room));
                    s = s.substring(room);
                }
                newline();
            }
            if (s.isEmpty()) return;
        }
        emitRaw(s);
    }

    private void emitRaw(String s) {
        anyOutput = true;
        skipAbsorb = false;
        write(s);
        int nl = s.lastIndexOf('\n');
        col = nl >= 0 ? s.length() - nl - 1 : col + s.length();
    }

    private void write(String s) {
        if (isString) {
            sbuf.append(s);
            return;
        }
        if (term) {
            RT.out.print(s);
            return;
        }
        try {
            w.write(s);
        } catch (IOException e) {
            transmit(e);
        }
    }

    /**
     * Start a new line. If it would be past the end of the page, ENDPAGE is raised instead; returns
     * true if a new page was started then (a SKIP or LINE that caused it goes no further).
     */
    boolean newline() {
        if (line >= pagesize && is(PRINT) && !endpageRaised && !isString && endPageEnabled() && endPage()) return true;
        write("\n");
        col = 0;
        anyOutput = true;
        line++;
        return false;
    }

    /** ENDPAGE is raised when it has an ON-unit, or OPEN gave PAGESIZE (see docs/language.md) */
    private boolean endPageEnabled() {
        return RT.hasUnit(condKey("ENDPAGE")) || pagesizeGiven;
    }

    /** ENDPAGE: returns true if a new page was started */
    private boolean endPage() {
        boolean unit = RT.hasUnit(condKey("ENDPAGE"));
        int before = page;
        endpageRaised = true;
        if (unit) {
            String[] f = fmt;
            int fp = fpos;
            boolean fd = fmtHasData;
            try {
                RT.raiseFile("ENDPAGE", this, null);
            } finally {
                fmt = f;
                fpos = fp;
                fmtHasData = fd;
            }
        } else {
            page();
        }
        return page != before;
    }

    void skip(long n) {
        if (skipAbsorb && n > 0) {
            skipAbsorb = false;
            n--;
            if (n == 0) return;
        }
        if (!anyOutput && n > 0) { // no blank line before the very first output line
            n--;
            if (n == 0) {
                col = 0;
                return;
            }
        }
        if (n <= 0) {
            if (col > 0) write("\r");
            col = 0;
            return;
        }
        for (long i = 0; i < n; i++) if (newline()) return;
    }

    void page() {
        if (!is(PRINT)) throw RT.signal("ERROR", "PAGE needs a PRINT file; " + name + " is not one");
        boolean started = anyOutput;
        if (term || isString) {
            if (col > 0) write("\n");
            if (anyOutput) write("\n");
        } else {
            if (col > 0) write("\n");
            if (anyOutput) write("\f");
            anyOutput = true;
        }
        col = 0;
        line = 1;
        if (started) page++; // the first PAGE of a newly opened file starts page 1
        started = true;
        endpageRaised = false;
    }

    /** LINE(n) */
    void lineTo(long n) {
        if (!is(PRINT)) throw RT.signal("ERROR", "LINE needs a PRINT file; " + name + " is not one");
        if (n < 1) n = 1;
        if (n < line || (n == line && col > 0)) {
            if (endPageEnabled() && !endpageRaised) {
                endPage(); // after ENDPAGE the LINE option goes no further
                return;
            }
            page();
        }
        while (line < n) {
            if (!anyOutput) {
                anyOutput = true;
                line++;
                write("\n");
                continue;
            }
            if (newline()) return;
        }
    }

    void listItem(String s) {
        if (col > 0) {
            if (is(PRINT)) {
                int next = (col / RT.TAB + 1) * RT.TAB;
                if (next + s.length() > linesize) newline();
                else emit(" ".repeat(next - col));
            } else {
                if (col + 1 + s.length() > linesize) newline();
                else emit(" ");
            }
        }
        emit(s);
        count++;
    }

    /** PUT LIST of a character string: quoted, except on a PRINT file */
    void listString(String s) {
        listItem(is(PRINT) || isString ? s : RT.quote(s));
    }

    // ------------------------------------------------------------- edit output

    void editBegin(String f) {
        editing = is(OUTPUT);
        fmt = f.isEmpty() ? new String[0] : f.split(",");
        if (f.indexOf('{') >= 0) fmt = expandGroups(fmt);
        fpos = 0;
        fmtHasData = false;
        for (String c : fmt) if (RT.isDataFormat(c)) fmtHasData = true;
    }

    void control(String c) {
        char k = c.charAt(0);
        int n = c.length() > 1 ? Integer.parseInt(c.substring(1)) : 1;
        switch (k) {
            case 'X': emit(" ".repeat(Math.max(n, 0))); break;
            case 'S': skip(n); break;
            case 'P': page(); break;
            case 'L': lineTo(n); break;
            case 'C': {
                int target = Math.max(n - 1, 0);
                if (col > target) newline();
                emit(" ".repeat(target - col));
                break;
            }
            default: throw new PLIError("ERROR", "bad format item " + c);
        }
    }

    String nextData() {
        if (!fmtHasData) throw RT.signal("ERROR", "format list has no data format items");
        while (true) {
            if (fpos >= fmt.length) fpos = 0;
            String c = fmt[fpos++];
            if (RT.isDataFormat(c)) {
                count++;
                return c.equals("N") ? "A" : c; // L on output: like A
            }
            control(c);
        }
    }

    /** {n ... }: a group repeated n times (a repetition factor computed at run time) */
    static String[] expandGroups(String[] codes) {
        List<String> out = new ArrayList<>();
        expandGroups(codes, new int[] {0}, out);
        return out.toArray(new String[0]);
    }

    private static void expandGroups(String[] codes, int[] i, List<String> out) {
        while (i[0] < codes.length) {
            String c = codes[i[0]++];
            if (c.equals("}")) return;
            if (c.startsWith("{")) {
                int n = Integer.parseInt(c.substring(1));
                List<String> group = new ArrayList<>();
                expandGroups(codes, i, group);
                for (int k = 0; k < n; k++) out.addAll(group);
            } else {
                out.add(c);
            }
        }
    }

    void editEnd() {
        try {
            while (fpos < fmt.length && !RT.isDataFormat(fmt[fpos])) control(fmt[fpos++]);
        } finally {
            editing = false;
        }
    }

    // ============================================================ stream input

    /** GET ... COPY: the characters read by the GET statement */
    StringBuilder copy;

    int rd() {
        int c = rd0();
        if (copy != null && c != -1) copy.append((char) c);
        return c;
    }

    private int rd0() {
        if (peekc != -2) {
            int c = peekc;
            peekc = -2;
            if (c == '\n') icol = 0;
            else if (c != -1) icol++;
            return c;
        }
        try {
            int c = raw();
            if (c == '\r') {
                int n = raw();
                if (n != '\n') rawPeek = n;
                c = '\n';
            }
            if (c == '\n') icol = 0;
            else if (c != -1) icol++;
            return c;
        } catch (IOException e) {
            transmit(e);
            return -1;
        }
    }

    private int rawPeek = -2;

    private int raw() throws IOException {
        if (rawPeek != -2) {
            int c = rawPeek;
            rawPeek = -2;
            return c;
        }
        return r.read();
    }

    /** look at the next character without taking it */
    int look() {
        if (peekc == -2) {
            int save = icol;
            int c = rd();
            icol = save;
            peekc = c;
        }
        return peekc;
    }

    String readToken() {
        int c;
        do {
            c = rd();
        } while (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',' || c == '\f');
        if (c == -1) return null;
        StringBuilder sb = new StringBuilder();
        if (c == '\'' || c == '"') {
            int q = c;
            while (true) {
                c = rd();
                if (c == -1) break;
                if (c == q) {
                    int n = look();
                    if (n == q) {
                        rd();
                        sb.append((char) q);
                        continue;
                    }
                    if (n == 'B' || n == 'b') rd();
                    break;
                }
                sb.append((char) c);
            }
            return sb.toString();
        }
        while (c != -1 && c != ' ' && c != '\t' && c != '\n' && c != '\r' && c != ',') {
            sb.append((char) c);
            int n = look();
            if (n == -1 || n == ' ' || n == '\t' || n == '\n' || n == '\r' || n == ',') break;
            c = rd();
        }
        return sb.toString();
    }

    private static boolean dataBlank(int c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }

    /**
     * GET DATA input: name=value items, separated by blanks or commas, up to a ';'.
     * Each item is {name as written, value (string constants unquoted), the item's text};
     * value is null for an item with no '='. Null at end of file before any item.
     */
    List<String[]> readDataItems() {
        List<String[]> items = new ArrayList<>();
        boolean any = false;
        while (true) {
            int c = look();
            while (c != -1 && (dataBlank(c) || c == ',')) {
                rd();
                c = look();
            }
            if (c == -1) return any ? items : null;
            any = true;
            if (c == ';') {
                rd();
                return items;
            }
            StringBuilder name = new StringBuilder();
            int depth = 0;
            while (true) {
                c = look();
                if (c == -1 || c == ';' || (c == '=' && depth == 0)) break;
                if (depth == 0 && (c == ',' || dataBlank(c)) && name.length() > 0) {
                    // a blank inside a name is only allowed before '=' or '('
                    int save = icol;
                    rd();
                    int n = look();
                    while (n != -1 && dataBlank(n)) {
                        rd();
                        n = look();
                    }
                    icol = save;
                    if (n == '=' || n == '(') continue;
                    break;
                }
                if (c == '(') depth++;
                if (c == ')') depth--;
                name.append((char) rd());
            }
            if (look() != '=') {
                items.add(new String[] {name.toString(), null, name.toString()});
                continue;
            }
            rd();
            c = look();
            while (c != -1 && dataBlank(c)) {
                rd();
                c = look();
            }
            StringBuilder val = new StringBuilder(), raw = new StringBuilder();
            if (c == '\'' || c == '"') {
                int q = rd();
                raw.append((char) q);
                while (true) {
                    c = rd();
                    if (c == -1) break;
                    raw.append((char) c);
                    if (c == q) {
                        if (look() == q) {
                            raw.append((char) rd());
                            val.append((char) q);
                            continue;
                        }
                        if (look() == 'B' || look() == 'b') raw.append((char) rd());
                        break;
                    }
                    val.append((char) c);
                }
            } else {
                while (c != -1 && !dataBlank(c) && c != ',' && c != ';') {
                    val.append((char) rd());
                    c = look();
                }
                raw.append(val);
            }
            items.add(new String[] {name.toString(), val.toString(), name.toString().trim() + "=" + raw});
        }
    }

    void skipLines(long n) {
        for (long i = 0; i < n; i++) {
            int c;
            do {
                c = rd();
            } while (c != -1 && c != '\n');
            if (c == -1) return;
        }
    }

    /** at the end of the current line (or of the file) */
    boolean atEol() {
        int c = look();
        return c == '\n' || c == -1;
    }

    /**
     * The next input field for GET EDIT: up to w characters of the current line (the rest of the
     * line if w &lt; 0). A field that would start at the end of a line starts on the next one.
     * Null at the end of the file.
     */
    /** the rest of the line (the L format item); the next item starts on the next line */
    String restOfLine() {
        if (look() == -1) return null;
        StringBuilder sb = new StringBuilder();
        while (!atEol()) sb.append((char) rd());
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\r') sb.setLength(sb.length() - 1);
        if (look() == '\n') rd();
        return sb.toString();
    }

    String field(int w) {
        if (look() == -1) return null;
        if (look() == '\n' && w != 0 && icol > 0) {
            rd();
            if (look() == -1) return null;
        }
        StringBuilder sb = new StringBuilder();
        while ((w < 0 || sb.length() < w) && !atEol()) sb.append((char) rd());
        return sb.toString();
    }

    void inControl(String c) {
        char k = c.charAt(0);
        int n = c.length() > 1 ? Integer.parseInt(c.substring(1)) : 1;
        switch (k) {
            case 'X':
                for (int i = 0; i < n && !atEol(); i++) rd();
                break;
            case 'S': skipLines(n); break;
            case 'C': {
                int target = Math.max(n - 1, 0);
                if (icol > target) skipLines(1);
                while (icol < target && !atEol()) rd();
                break;
            }
            default:
                throw RT.signal("ERROR", (k == 'P' ? "PAGE" : k == 'L' ? "LINE" : c) + " cannot be used in GET EDIT");
        }
    }

    /** Next data format item for GET EDIT, doing control items on the way. */
    String nextInData() {
        if (!fmtHasData) throw RT.signal("ERROR", "format list has no data format items");
        while (true) {
            if (fpos >= fmt.length) fpos = 0;
            String c = fmt[fpos++];
            if (RT.isDataFormat(c)) return c;
            inControl(c);
        }
    }

    void inEditEnd() {
        while (fpos < fmt.length && !RT.isDataFormat(fmt[fpos])) inControl(fmt[fpos++]);
    }

    // ============================================================== record I/O

    /** the bytes of a record of a TYPE(LLZZ, LL, VARMS or VARLS) file; null at the end */
    private byte[] readPrefixed(InputStream in) throws IOException {
        int n = prefix == LLZZ ? 4 : 2;
        byte[] h = in.readNBytes(n);
        if (h.length == 0) return null;
        if (h.length < n) throw RT.signal("ERROR", "file " + name + " ends inside a record's length prefix");
        int len = prefix == VARLS ? (h[0] & 0xFF) | (h[1] & 0xFF) << 8 : (h[0] & 0xFF) << 8 | (h[1] & 0xFF);
        if (prefix == LLZZ || prefix == LL) {
            if (len < n) throw RT.signal("ERROR", "file " + name + " has a record length of " + len
                    + ", shorter than its " + n + "-byte prefix: is it TYPE(" + (prefix == LLZZ ? "LLZZ" : "LL") + ")?");
            len -= n;
        }
        byte[] b = in.readNBytes(len);
        if (b.length < len) throw RT.signal("ERROR", "file " + name + " ends inside a record (" + b.length + " of " + len + " bytes)");
        return b;
    }

    private void writePrefix(OutputStream o, int len) throws IOException {
        int n = prefix == LLZZ ? 4 : 2;
        int v = prefix == LLZZ || prefix == LL ? len + n : len;
        if (v > 0xFFFF) throw RT.signal("ERROR", "a record of " + len + " bytes is too long for file " + name + "'s 2-byte length");
        if (prefix == VARLS) {
            o.write(v);
            o.write(v >> 8);
        } else {
            o.write(v >> 8);
            o.write(v);
        }
        if (prefix == LLZZ) {
            o.write(0);
            o.write(0);
        }
    }

    /**
     * How the characters of this file's records are held: its CHARSET; else, for text lines, ASCII,
     * and for records of bytes (fixed-length, with length prefixes, REGIONAL, INDEXED) as in storage
     */
    CharMap recordMap() {
        CharMap rep = CharMap.rep;
        if (charset != null) {
            switch (charset) {
                case "ASCII": return CharMap.ASCII;
                case "EBCDIC": return rep.ascii() ? CharMap.EBCDIC037 : rep;
                default: return rep;
            }
        }
        boolean bytes = fixed || prefix != 0 || org != CONSECUTIVE;
        return bytes ? rep : CharMap.ASCII;
    }

    static byte[] readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c = in.read();
        if (c == -1) return null;
        while (c != -1 && c != '\n') {
            b.write(c);
            c = in.read();
        }
        byte[] x = b.toByteArray();
        if (x.length > 0 && x[x.length - 1] == '\r') x = java.util.Arrays.copyOf(x, x.length - 1);
        return x;
    }

    private byte[] readFixed(InputStream in) throws IOException {
        byte[] b = in.readNBytes(recsize);
        if (b.length == 0) return null;
        if (b.length < recsize) {
            RT.fileCondition("RECORD", this, null, "the last record of file " + name + " is only " + b.length
                    + " bytes long (RECSIZE is " + recsize + ")");
            b = java.util.Arrays.copyOf(b, recsize);
        }
        return b;
    }

    /** RECSIZE, or the size of the first record transmitted */
    private void sizeFrom(int len) {
        if (recsize < 0) recsize = len;
    }

    private static final byte DUMMY = (byte) 0xFF;

    private long regions() throws IOException {
        return recsize <= 0 ? 0 : raf.length() / recsize;
    }

    private byte[] region(long k) throws IOException {
        if (k < 0 || k >= regions()) return null;
        byte[] b = new byte[recsize];
        raf.seek(k * recsize);
        raf.readFully(b);
        if (b.length > 0 && b[0] == DUMMY) return null;
        return b;
    }

    private void putRegion(long k, byte[] b) throws IOException {
        long n = regions();
        if (k >= n) {
            byte[] d = new byte[recsize];
            java.util.Arrays.fill(d, DUMMY);
            raf.seek(n * recsize);
            for (long i = n; i < k; i++) raf.write(d);
        }
        raf.seek(k * recsize);
        raf.write(b);
    }

    private long regionKey(String key) {
        try {
            return new BigDecimal(key.trim()).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            RT.fileCondition("KEY", this, key, "'" + key + "' is not a region number (file " + name + ")");
            return -1;
        }
    }

    /** REGIONAL(2) or (3) (0: not): an INDEXED-style store keyed by region number, then recorded key */
    int regional;

    /** a REGIONAL(2)/(3) source key: its rightmost 8 characters are the region number, the rest the recorded key */
    private String[] splitSource(String key) {
        String k = key;
        String rk = k.length() > 8 ? normKey(k.substring(0, k.length() - 8)) : "";
        String reg = (k.length() > 8 ? k.substring(k.length() - 8) : k).trim();
        long r;
        try {
            r = Long.parseLong(reg);
        } catch (NumberFormatException e) {
            r = -1;
        }
        if (r < 0 || r > 9999999999L) {
            keyErr(key, "file " + name + ": the key '" + key + "' does not end with a region number (its last 8 characters)");
            return null;
        }
        return new String[] {String.format("%010d", r), rk};
    }

    /** the stored key a WRITE with source key 'key' makes */
    String storeKey(String key) {
        if (regional == 0) return normKey(key);
        String[] p = splitSource(key);
        return p == null ? null : p[0] + p[1];
    }

    /** the stored key of the record a READ, REWRITE or DELETE with source key 'key' refers to (null: none) */
    String findKey(String key) {
        if (regional == 0) return normKey(key);
        String[] p = splitSource(key);
        if (p == null) return null;
        if (p[1].isEmpty()) {
            String k = index.ceilingKey(p[0]);
            return k != null && k.startsWith(p[0]) ? k : p[0];
        }
        if (regional == 3) return p[0] + p[1];
        // REGIONAL(2): the search starts at the region and goes on through the following ones
        for (String k : index.tailMap(p[0], true).keySet()) if (k.substring(10).equals(p[1])) return k;
        return p[0] + p[1];
    }

    /** a stored key as KEYTO gives it: the recorded key, then the region number (a source key for the record) */
    String sourceKey(String k) {
        if (regional == 0) return k;
        return k.substring(10) + String.format("%08d", Long.parseLong(k.substring(0, 10)));
    }

    static String normKey(String k) {
        int n = k.length();
        while (n > 0 && k.charAt(n - 1) == ' ') n--;
        return k.substring(0, n);
    }

    private void needOrg(String stmt, boolean keyed) {
        if (keyed && org == CONSECUTIVE)
            throw RT.signal("ERROR", stmt + ": file " + name + " is CONSECUTIVE, so it has no keys"
                    + " (use ENVIRONMENT(REGIONAL(1)) or ENVIRONMENT(INDEXED))");
    }

    private RuntimeException keyErr(String key, String msg) {
        RT.fileCondition("KEY", this, key, msg);
        return null;
    }

    /**
     * READ: the next record, or the one with the given key. Returns the record (null after
     * ENDFILE or KEY when the ON-unit returns); keyOut[0] receives the record's key.
     */
    private void notTypeU(String stmt) {
        if (typeU && org == CONSECUTIVE)
            throw RT.signal("ERROR", stmt + " cannot be used on file " + name + ", which is TYPE(U): use FILEREAD and FILEWRITE");
    }

    // ------------------------------------------------- FILEREAD, FILEWRITE, FILESEEK, FILETELL (TYPE(U))

    private RandomAccessFile bytesFile(String fn) {
        if (!open) throw RT.signal("ERROR", fn + ": file " + name + " is not open");
        if (!typeU || raf == null)
            throw RT.signal("ERROR", fn + " needs a RECORD file opened with ENVIRONMENT(TYPE(U)), and " + name + " is not one");
        return raf;
    }

    synchronized byte[] fileRead(long n) {
        RandomAccessFile f = bytesFile("FILEREAD");
        if (!is(INPUT) && !is(UPDATE)) throw RT.signal("ERROR", "FILEREAD: file " + name + " is open for OUTPUT");
        try {
            byte[] b = new byte[(int) Math.max(0, Math.min(n, Integer.MAX_VALUE - 8))];
            int got = 0;
            while (got < b.length) {
                int k = f.read(b, got, b.length - got);
                if (k < 0) break;
                got += k;
            }
            return got == b.length ? b : java.util.Arrays.copyOf(b, got);
        } catch (IOException e) {
            transmit(e);
            return new byte[0];
        }
    }

    synchronized long fileWrite(byte[] b) {
        RandomAccessFile f = bytesFile("FILEWRITE");
        if (!is(OUTPUT) && !is(UPDATE)) throw RT.signal("ERROR", "FILEWRITE: file " + name + " is open for INPUT");
        try {
            f.write(b);
            return b.length;
        } catch (IOException e) {
            transmit(e);
            return 0;
        }
    }

    /** FILESEEK: from the start (-1), the position (0) or the end (1); 0 if done */
    synchronized long fileSeek(long n, long origin) {
        RandomAccessFile f = bytesFile("FILESEEK");
        try {
            long base = origin < 0 ? 0 : origin == 0 ? f.getFilePointer() : f.length();
            if (origin < -1 || origin > 1 || base + n < 0) return 1;
            f.seek(base + n);
            return 0;
        } catch (IOException e) {
            return 1;
        }
    }

    synchronized long fileTell() {
        try {
            return bytesFile("FILETELL").getFilePointer();
        } catch (IOException e) {
            return -1;
        }
    }

    synchronized byte[] read(String key, String[] keyOut) {
        notTypeU("READ");
        if (!is(INPUT) && !is(UPDATE))
            throw RT.signal("ERROR", "READ is not allowed on file " + name + ", which is open as " + attrText(attrs));
        if (key != null) needOrg("READ ... KEY", true);
        if (key == null && is(DIRECT)) throw RT.signal("ERROR", "READ on DIRECT file " + name + " needs KEY");
        try {
            byte[] b;
            switch (org) {
                case CONSECUTIVE:
                    if (recs != null) {
                        b = recPos < recs.size() ? recs.get(recPos++) : null;
                    } else if (raf != null) {
                        if (recsize <= 0) throw RT.signal("UNDEFINEDFILE", "file " + name + " needs RECSIZE");
                        long p = raf.getFilePointer();
                        if (p >= raf.length()) b = null;
                        else {
                            b = new byte[recsize];
                            int n = raf.read(b);
                            if (n < recsize) b = java.util.Arrays.copyOf(b, Math.max(n, 0));
                        }
                        lastRegion = p;
                    } else {
                        b = prefix != 0 ? readPrefixed(rin) : fixed ? (recsize > 0 ? readFixed(rin) : null) : readLine(rin);
                        if (fixed && recsize <= 0) throw RT.signal("UNDEFINEDFILE", "file " + name
                                + " has fixed-length records, so it needs ENVIRONMENT(... RECSIZE(n))");
                    }
                    if (b == null) {
                        endfile();
                        return null;
                    }
                    hasLast = true;
                    return b;
                case REGIONAL: {
                    long k;
                    if (key != null) {
                        k = regionKey(key);
                        if (k < 0) return null;
                        b = recsize > 0 ? region(k) : null;
                        if (b == null) {
                            keyErr(key, "file " + name + " has no record in region " + k);
                            return null;
                        }
                    } else {
                        k = lastRegion;
                        long n = regions();
                        b = null;
                        while (++k < n) {
                            b = region(k);
                            if (b != null) break;
                        }
                        if (b == null) {
                            lastRegion = n;
                            endfile();
                            return null;
                        }
                    }
                    lastRegion = k;
                    hasLast = true;
                    keyOut[0] = Long.toString(k);
                    return b;
                }
                default: {
                    String k;
                    if (key != null) {
                        k = findKey(key);
                        if (k == null) return null;
                        b = index.get(k);
                        if (b == null) {
                            keyErr(key, "file " + name + " has no record with key '" + k + "'");
                            return null;
                        }
                    } else {
                        k = lastKey == null ? (index.isEmpty() ? null : index.firstKey()) : index.higherKey(lastKey);
                        if (k == null) {
                            endfile();
                            return null;
                        }
                        b = index.get(k);
                    }
                    lastKey = k;
                    hasLast = true;
                    keyOut[0] = sourceKey(k);
                    return b;
                }
            }
        } catch (IOException e) {
            transmit(e);
            return null;
        }
    }

    private void endfile() {
        hasLast = false;
        if (quietEnd) return; // a file of the sort program (SORTIN): READ gives null
        RT.fileCondition("ENDFILE", this, null, "end of file reached on file " + name);
    }

    /** fixed-length record: exactly recsize bytes (RECORD condition if the variable is a different size) */
    private byte[] fit(byte[] b) {
        sizeFrom(b.length);
        if (b.length == recsize) return b;
        RT.fileCondition("RECORD", this, null, "a record of " + b.length + " bytes written to file " + name
                + ", whose records are " + recsize + " bytes");
        byte[] x = java.util.Arrays.copyOf(b, recsize);
        if (b.length < recsize) java.util.Arrays.fill(x, b.length, recsize, (byte) ' ');
        return x;
    }

    /** LOCATE: the record allocated last, written by the next WRITE, LOCATE or CLOSE of the file */
    private Object[] locParts;
    private String locLayout, locKey;

    synchronized void locate(Object[] parts, String layout, String key) {
        flushLocate();
        locParts = parts;
        locLayout = layout;
        locKey = key;
    }

    synchronized void flushLocate() {
        if (locParts == null) return;
        Object[] p = locParts;
        locParts = null;
        write(encode(p, locLayout, recordMap()), locKey);
    }

    synchronized void write(byte[] b, String key) {
        notTypeU("WRITE");
        flushLocate();
        boolean keyedOrg = org != CONSECUTIVE;
        if (!is(OUTPUT) && !(is(UPDATE) && keyedOrg))
            throw RT.signal("ERROR", "WRITE is not allowed on file " + name + ", which is open as " + attrText(attrs));
        if (key != null) needOrg("WRITE ... KEYFROM", true);
        try {
            switch (org) {
                case CONSECUTIVE:
                    if (prefix != 0) {
                        if (recsize > 0 && b.length > recsize)
                            RT.fileCondition("RECORD", this, null, "a record of " + b.length + " bytes written to file " + name
                                    + ", whose records are at most " + recsize + " bytes");
                        writePrefix(rout, b.length);
                        rout.write(b);
                    } else if (fixed) {
                        if (recsize <= 0) sizeFrom(b.length);
                        rout.write(fit(b));
                    } else {
                        for (byte x : b) if (x == '\n') {
                            RT.fileCondition("RECORD", this, null, "a record written to text file " + name
                                    + " contains a new-line byte; use ENVIRONMENT(F RECSIZE(n)) for binary data");
                            break;
                        }
                        rout.write(b);
                        rout.write('\n');
                    }
                    if (net != null) rout.flush(); // a tcp:// file sends each record at once
                    return;
                case REGIONAL: {
                    long k;
                    if (key != null) {
                        k = regionKey(key);
                        if (k < 0) return;
                    } else if (is(DIRECT)) {
                        throw RT.signal("ERROR", "WRITE on DIRECT file " + name + " needs KEYFROM");
                    } else {
                        k = lastRegion + 1;
                    }
                    byte[] rec = fit(b);
                    if (rec.length > 0 && rec[0] == DUMMY) rec[0] = 0;
                    if (region(k) != null) {
                        keyErr(key, "file " + name + " already has a record in region " + k + " (use REWRITE to replace it)");
                        return;
                    }
                    putRegion(k, rec);
                    lastRegion = k;
                    return;
                }
                default: {
                    if (key == null) throw RT.signal("ERROR", "WRITE on INDEXED file " + name + " needs KEYFROM");
                    String k = storeKey(key);
                    if (k == null) return;
                    if (index.containsKey(k)) {
                        keyErr(key, "file " + name + " already has a record with key '" + k + "' (use REWRITE to replace it)");
                        return;
                    }
                    index.put(k, b);
                    lastKey = k;
                    dirty = true;
                }
            }
        } catch (IOException e) {
            transmit(e);
        }
    }

    synchronized void rewrite(byte[] b, String key) {
        notTypeU("REWRITE");
        if (!is(UPDATE))
            throw RT.signal("ERROR", "REWRITE needs file " + name + " to be open for UPDATE (it is " + attrText(attrs) + ")");
        if (key != null) needOrg("REWRITE ... KEY", true);
        if (key == null && is(DIRECT)) throw RT.signal("ERROR", "REWRITE on DIRECT file " + name + " needs KEY");
        if (key == null && !hasLast) throw RT.signal("ERROR", "REWRITE without KEY on file " + name
                + " needs a record that was just READ");
        try {
            switch (org) {
                case CONSECUTIVE:
                    if (recs != null) {
                        recs.set(recPos - 1, b);
                        dirty = true;
                    } else {
                        raf.seek(lastRegion);
                        raf.write(fit(b));
                    }
                    break;
                case REGIONAL: {
                    long k = key != null ? regionKey(key) : lastRegion;
                    if (k < 0) return;
                    if (region(k) == null) {
                        keyErr(key, "file " + name + " has no record in region " + k + " to REWRITE");
                        return;
                    }
                    byte[] rec = fit(b);
                    if (rec.length > 0 && rec[0] == DUMMY) rec[0] = 0;
                    putRegion(k, rec);
                    break;
                }
                default: {
                    String k = key != null ? findKey(key) : lastKey;
                    if (k == null) return;
                    if (!index.containsKey(k)) {
                        keyErr(key, "file " + name + " has no record with key '" + k + "' to REWRITE");
                        return;
                    }
                    index.put(k, b);
                    dirty = true;
                }
            }
        } catch (IOException e) {
            transmit(e);
        }
        hasLast = false;
    }

    synchronized void delete(String key) {
        if (!is(UPDATE))
            throw RT.signal("ERROR", "DELETE needs file " + name + " to be open for UPDATE (it is " + attrText(attrs) + ")");
        if (org == CONSECUTIVE) throw RT.signal("ERROR", "DELETE: records cannot be deleted from CONSECUTIVE file " + name);
        if (key == null && is(DIRECT)) throw RT.signal("ERROR", "DELETE on DIRECT file " + name + " needs KEY");
        if (key == null && !hasLast) throw RT.signal("ERROR", "DELETE without KEY on file " + name
                + " needs a record that was just READ");
        try {
            if (org == REGIONAL) {
                long k = key != null ? regionKey(key) : lastRegion;
                if (k < 0) return;
                if (region(k) == null) {
                    keyErr(key, "file " + name + " has no record in region " + k + " to DELETE");
                    return;
                }
                byte[] d = new byte[recsize];
                java.util.Arrays.fill(d, DUMMY);
                putRegion(k, d);
            } else {
                String k = key != null ? findKey(key) : lastKey;
                if (k == null) return;
                if (index.remove(k) == null) {
                    keyErr(key, "file " + name + " has no record with key '" + k + "' to DELETE");
                    return;
                }
                dirty = true;
            }
        } catch (IOException e) {
            transmit(e);
        }
        hasLast = false;
    }

    // ------------------------------------------------- INDEXED data set format

    private static final byte[] MAGIC = "PLI-INDEXED 1\n".getBytes(StandardCharsets.ISO_8859_1);

    private void loadIndex() throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            byte[] m = in.readNBytes(MAGIC.length);
            if (m.length == 0) return;
            if (!java.util.Arrays.equals(m, MAGIC)) throw new IOException(path + " is not an INDEXED data set written by this run-time");
            while (true) {
                int kl;
                try {
                    kl = in.readUnsignedShort();
                } catch (EOFException e) {
                    break;
                }
                byte[] k = in.readNBytes(kl);
                int rl = in.readInt();
                byte[] r = in.readNBytes(rl);
                if (k.length < kl || r.length < rl) throw new IOException(path + " is damaged");
                index.put(new String(k, StandardCharsets.ISO_8859_1), r);
            }
        }
    }

    private void saveIndex() throws IOException {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
            o.write(MAGIC);
            for (Map.Entry<String, byte[]> e : index.entrySet()) {
                byte[] k = e.getKey().getBytes(StandardCharsets.ISO_8859_1);
                o.writeShort(k.length);
                o.write(k);
                o.writeInt(e.getValue().length);
                o.write(e.getValue());
            }
        }
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
    }

    // ============================================================ record layout

    /**
     * Encode the storage of a variable into record bytes. layout has one item per element of
     * parts: Bn (FIXED BIN, n bytes), Pp.q (packed decimal), En (FLOAT, n bytes), Cn (CHAR(n)),
     * Vn (CHAR(n) VARYING), Tn (BIT(n)); or the single item Ln: the record is the current value of
     * a CHAR(n) VARYING variable.
     */
    /** "S<d>|...": an array of structures (d dimensions), transmitted element by element: the number of elements */
    private static int structElems(Object[] parts, String layout) {
        int d = Integer.parseInt(layout.substring(1, layout.indexOf('|')));
        PArr a = (PArr) parts[0];
        int n = 1;
        for (int k = 0; k < d; k++) n *= a.ext[k];
        return n;
    }

    static byte[] encode(Object[] parts, String layout) {
        return encode(parts, layout, CharMap.rep);
    }

    /** the bytes storage parts takes in layout, without encoding it; -1 if that depends on the values */
    static long layoutBytes(Object[] parts, String layout) {
        if (Mapping.is(layout)) return Mapping.size(parts, layout);
        String body = layout.startsWith("S") ? layout.substring(layout.indexOf('|') + 1) : layout;
        if (body.isEmpty()) return 0;
        String[] items = body.split(",");
        if (items.length != parts.length) return -1;
        long n = 0;
        for (int i = 0; i < items.length; i++) {
            int k = size(items[i]);
            if (k < 0) return -1;
            n += (long) k * (parts[i] instanceof PArr ? ((PArr) parts[i]).size : 1);
        }
        return n;
    }

    /** cm: how characters are held as bytes (the storage's representation, or a file's CHARSET) */
    static byte[] encode(Object[] parts, String layout, CharMap cm) {
        if (Mapping.is(layout)) return Mapping.encode(parts, layout, cm);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (layout.startsWith("S")) {
            int n = structElems(parts, layout);
            String[] items = layout.substring(layout.indexOf('|') + 1).split(",");
            for (int e = 0; e < n; e++) {
                for (int i = 0; i < parts.length; i++) {
                    PArr a = (PArr) parts[i];
                    int per = a.size / Math.max(n, 1);
                    for (int j = e * per; j < (e + 1) * per; j++) encodeOne(o, items[i], a, j, cm);
                }
            }
            return o.toByteArray();
        }
        String[] items = layout.split(",");
        for (int i = 0; i < parts.length; i++) {
            String it = items[i];
            Object p = parts[i];
            if (p instanceof PArr) {
                PArr a = (PArr) p;
                for (int j = 0; j < a.size; j++) encodeOne(o, it, a, j, cm);
            } else {
                encodeOne(o, it, p, -1, cm);
            }
        }
        return o.toByteArray();
    }

    static Object elemOf(Object p, int j) { return elem(p, j); }

    static void storeOf(Object p, int j, Object v) { store(p, j, v); }

    private static Object elem(Object p, int j) {
        if (j < 0) {
            if (p instanceof long[]) return ((long[]) p)[0];
            if (p instanceof double[]) return ((double[]) p)[0];
            if (p instanceof BigDecimal[]) return ((BigDecimal[]) p)[0];
            if (p instanceof Object[] && !(p instanceof String[])) return ((Object[]) p)[0];
            return ((String[]) p)[0];
        }
        PArr a = (PArr) p;
        if (a.l != null) return a.l[j];
        if (a.d != null) return a.d[j];
        if (a.b != null) return a.b[j];
        if (a.o != null) return a.o[j];
        return a.s[j];
    }

    static void encodeOne(ByteArrayOutputStream o, String it, Object p, int j, CharMap cm) {
        Object v = elem(p, j);
        char k = it.charAt(0);
        String spec = it.substring(1);
        switch (k) {
            case 'B':
            case 'W': {
                int n = Integer.parseInt(spec);
                long x = (Long) v;
                for (int i = n - 1; i >= 0; i--) o.write((int) (x >>> (8 * i)));
                break;
            }
            case 'A': {
                // POINTER, OFFSET or HANDLE: its address (see Ptrs.value), in n bytes
                int n = Integer.parseInt(spec);
                long x = Ptrs.value(v);
                for (int i = n - 1; i >= 0; i--) o.write((int) (x >>> (8 * i)));
                break;
            }
            case 'K': {
                // FIXED BIN(p,q): n bytes holding the value times 2**q
                String[] nq = spec.split("\\.");
                int n = Integer.parseInt(nq[0]), q = Integer.parseInt(nq[1]);
                BigDecimal d = (BigDecimal) v;
                long x = (q >= 0 ? d.multiply(BigDecimal.valueOf(2).pow(q)) : d.divide(BigDecimal.valueOf(2).pow(-q))).longValue();
                for (int i = n - 1; i >= 0; i--) o.write((int) (x >>> (8 * i)));
                break;
            }
            case 'U': {
                // BIT(n) VARYING: a 2-byte length in bits, then room for n bits
                int n = Integer.parseInt(spec);
                String s = (String) v;
                if (s.length() > n) s = s.substring(0, n);
                o.write(s.length() >> 8);
                o.write(s.length());
                String f = RT.fitBit(s, n);
                for (int i = 0; i < n; i += 8) {
                    int x = 0;
                    for (int b = 0; b < 8; b++) x = (x << 1) | (i + b < n && f.charAt(i + b) == '1' ? 1 : 0);
                    o.write(x);
                }
                break;
            }
            case 'P': {
                String[] pq = spec.split("\\.");
                int prec = Integer.parseInt(pq[0]), scale = Integer.parseInt(pq[1]);
                BigDecimal d = v instanceof Long ? BigDecimal.valueOf((Long) v) : (BigDecimal) v;
                BigInteger u = d.setScale(scale, RoundingMode.DOWN).unscaledValue();
                String digits = u.abs().toString();
                int nd = prec % 2 == 0 ? prec + 1 : prec;
                if (digits.length() > nd) digits = digits.substring(digits.length() - nd);
                digits = "0".repeat(nd - digits.length()) + digits;
                int sign = u.signum() < 0 ? 0xD : 0xC;
                for (int i = 0; i < nd - 1; i += 2)
                    o.write(((digits.charAt(i) - '0') << 4) | (digits.charAt(i + 1) - '0'));
                o.write(((digits.charAt(nd - 1) - '0') << 4) | sign);
                break;
            }
            case 'E': {
                int n = Integer.parseInt(spec);
                double d = (Double) v;
                int nb = n == 4 ? 4 : 8;
                long bits = hexadec ? HexFloat.encode(d, nb) : n == 4 ? Float.floatToIntBits((float) d) & 0xFFFFFFFFL : Double.doubleToLongBits(d);
                for (int i = nb - 1; i >= 0; i--) o.write((int) (bits >>> (8 * i)));
                for (int i = nb; i < n; i++) o.write(0);
                break;
            }
            case 'Q': {
                Pic pc = RT.fmtPic(it);
                String t = v instanceof Double ? pc.edit((Double) v)
                        : pc.edit(v instanceof Long ? BigDecimal.valueOf((Long) v) : (BigDecimal) v);
                byte[] b = cm.bytes(t);
                o.write(b, 0, b.length);
                break;
            }
            case 'C': {
                int n = Integer.parseInt(spec);
                if (n < 0) n = ((String) v).length(); // a length known at run time: the value has it
                byte[] b = cm.bytes(RT.fitChar((String) v, n));
                o.write(b, 0, b.length);
                break;
            }
            case 'G': case 'J': {
                // WIDECHAR(n): UTF-16, big-endian, 2 bytes a character; J: VARYING, after a 2-byte count
                int n = Integer.parseInt(spec);
                String s = (String) v;
                if (n < 0) n = s.length();
                if (s.length() > n) s = s.substring(0, n);
                if (k == 'J') {
                    o.write(s.length() >> 8);
                    o.write(s.length());
                }
                s = RT.fitChar(s, n);
                for (int i = 0; i < n; i++) {
                    o.write(s.charAt(i) >> 8);
                    o.write(s.charAt(i));
                }
                break;
            }
            case 'Y': {
                // WIDECHAR VARYINGZ: the characters (UTF-16, big-endian), then a 2-byte null (2n + 2 bytes in all)
                int n = Integer.parseInt(spec);
                String s = (String) v;
                if (s.length() > n) s = s.substring(0, n);
                for (int i = 0; i < s.length(); i++) {
                    o.write(s.charAt(i) >> 8);
                    o.write(s.charAt(i));
                }
                for (int i = 2 * s.length(); i < 2 * n + 2; i++) o.write(0);
                break;
            }
            case 'Z': {
                // VARYINGZ: the characters, then a null byte (n + 1 bytes in all)
                int n = Integer.parseInt(spec);
                String s = (String) v;
                if (s.length() > n) s = s.substring(0, n);
                byte[] b = cm.bytes(s);
                o.write(b, 0, b.length);
                for (int i = b.length; i <= n; i++) o.write(0);
                break;
            }
            case 'V': {
                int n = Integer.parseInt(spec);
                String s = (String) v;
                if (s.length() > n) s = s.substring(0, n);
                o.write(s.length() >> 8);
                o.write(s.length());
                byte[] b = cm.bytes(RT.fitChar(s, n));
                o.write(b, 0, b.length);
                break;
            }
            case 'L': {
                byte[] b = cm.bytes((String) v);
                o.write(b, 0, b.length);
                break;
            }
            case 'R': case 'D': case 'N': {
                byte[] b = ucharBytes((String) v, k, Integer.parseInt(spec));
                o.write(b, 0, b.length);
                break;
            }
            case 'T': {
                int n = Integer.parseInt(spec);
                String s = RT.fitBit((String) v, n);
                for (int i = 0; i < n; i += 8) {
                    int x = 0;
                    for (int b = 0; b < 8; b++) x = (x << 1) | (i + b < n && s.charAt(i + b) == '1' ? 1 : 0);
                    o.write(x);
                }
                break;
            }
            default: throw new IllegalStateException("layout " + it);
        }
    }

    // ------------------------------------------------------------------ UCHAR: UTF-8, in 4 bytes a character

    /**
     * The bytes of UCHAR value s, as IBM stores them: its UTF-8 (1 to 4 bytes a character) in 4n bytes. kind 'R':
     * UCHAR(n), s fitted to n characters, the rest blanks; 'D': VARYING, a 2-byte count of characters first, the
     * rest blanks; 'N': VARYINGZ, then a '00'x, the rest '00'x too (4n + 1 bytes in all).
     */
    public static byte[] ucharBytes(String s, char kind, int n) {
        int c = s.codePointCount(0, s.length());
        if (c > n) {
            s = s.substring(0, s.offsetByCodePoints(0, n));
            c = n;
        }
        if (kind == 'N') {
            int z = s.indexOf('\0');
            if (z >= 0) {
                s = s.substring(0, z);
                c = s.codePointCount(0, s.length());
            }
        }
        if (kind == 'R' && c < n) s = s + " ".repeat(n - c);
        byte[] u = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int pre = kind == 'D' ? 2 : 0;
        byte[] b = new byte[size(kind + String.valueOf(n))];
        java.util.Arrays.fill(b, kind == 'N' ? (byte) 0 : (byte) ' ');
        if (pre == 2) {
            b[0] = (byte) (c >> 8);
            b[1] = (byte) c;
        }
        System.arraycopy(u, 0, b, pre, u.length);
        return b;
    }

    /** the UCHAR value of kind 'R', 'D' or 'N' (see ucharBytes), of n characters at most, in the bytes at r[at] */
    public static String ucharString(byte[] r, int at, char kind, int n) {
        int max = n;
        int end = Math.min(r.length, at + size(kind + String.valueOf(n)));
        if (kind == 'D') {
            max = Math.min(n, at + 1 < r.length ? byteAt(r, at) << 8 | byteAt(r, at + 1) : 0);
            at += 2;
        }
        return utf8(r, at, end, max, kind == 'N');
    }

    /** at most max characters of the UTF-8 in r[at..end) (to a '00'x if nul); a byte that starts no character: U+FFFD */
    static String utf8(byte[] r, int at, int end, int max, boolean nul) {
        StringBuilder sb = new StringBuilder();
        int i = at;
        for (int c = 0; c < max && i < end; c++) {
            int b = r[i] & 0xFF;
            if (nul && b == 0) break;
            int len = b < 0x80 ? 1 : b >= 0xC2 && b < 0xE0 ? 2 : b >= 0xE0 && b < 0xF0 ? 3 : b >= 0xF0 && b < 0xF5 ? 4 : 0;
            int cp = len == 1 ? b : len == 2 ? b & 0x1F : len == 3 ? b & 0x0F : b & 0x07;
            boolean ok = len > 0 && i + len <= end;
            for (int k = 1; ok && k < len; k++) {
                int x = r[i + k] & 0xFF;
                if ((x & 0xC0) != 0x80) ok = false;
                else cp = cp << 6 | (x & 0x3F);
            }
            if (ok && (len == 3 && (cp < 0x800 || cp >= 0xD800 && cp < 0xE000) || len == 4 && (cp < 0x10000 || cp > 0x10FFFF)))
                ok = false;
            if (ok) {
                sb.appendCodePoint(cp);
                i += len;
            } else {
                sb.append('\uFFFD');
                i++;
            }
        }
        return sb.toString();
    }

    public static int size(String it) {
        char k = it.charAt(0);
        String spec = it.substring(1);
        switch (k) {
            case 'P': return (Integer.parseInt(spec.split("\\.")[0]) + 2) / 2;
            case 'Q': return RT.fmtPic(it).len;
            case 'V': return Integer.parseInt(spec) + 2;
            case 'Z': return Integer.parseInt(spec) + 1;
            case 'G': return 2 * Integer.parseInt(spec);
            case 'J': case 'Y': return 2 * Integer.parseInt(spec) + 2;
            case 'T': return (Integer.parseInt(spec) + 7) / 8;
            case 'U': return (Integer.parseInt(spec) + 7) / 8 + 2;
            case 'K': return Integer.parseInt(spec.split("\\.")[0]);
            case 'L': return -1;
            case 'R': return 4 * Integer.parseInt(spec);
            case 'D': return 4 * Integer.parseInt(spec) + 2;
            case 'N': return 4 * Integer.parseInt(spec) + 1;
            default: return Integer.parseInt(spec);
        }
    }

    /** Decode record bytes into the storage of a variable. Returns the number of bytes the variable takes. */
    static int decode(byte[] rec, Object[] parts, String layout) {
        return decode(rec, parts, layout, CharMap.rep);
    }

    static int decode(byte[] rec, Object[] parts, String layout, CharMap cm) {
        if (Mapping.is(layout)) return Mapping.decode(rec, parts, layout, cm);
        int[] pos = {0};
        if (layout.startsWith("S")) {
            int n = structElems(parts, layout);
            String[] items = layout.substring(layout.indexOf('|') + 1).split(",");
            for (int e = 0; e < n; e++) {
                for (int i = 0; i < parts.length; i++) {
                    PArr a = (PArr) parts[i];
                    int per = a.size / Math.max(n, 1);
                    for (int j = e * per; j < (e + 1) * per; j++) decodeOne(rec, pos, items[i], a, j, cm);
                }
            }
            return pos[0];
        }
        String[] items = layout.split(",");
        for (int i = 0; i < parts.length; i++) {
            String it = items[i];
            Object p = parts[i];
            if (p instanceof PArr) {
                PArr a = (PArr) p;
                for (int j = 0; j < a.size; j++) decodeOne(rec, pos, it, a, j, cm);
            } else {
                decodeOne(rec, pos, it, p, -1, cm);
            }
        }
        return pos[0];
    }

    private static int byteAt(byte[] r, int i) { return i < r.length ? r[i] & 0xFF : ' '; }

    private static void store(Object p, int j, Object v) {
        if (j < 0) {
            if (p instanceof long[]) ((long[]) p)[0] = v instanceof BigDecimal ? ((BigDecimal) v).longValue() : (Long) v;
            else if (p instanceof double[]) ((double[]) p)[0] = (Double) v;
            else if (p instanceof BigDecimal[]) ((BigDecimal[]) p)[0] = v instanceof Long ? BigDecimal.valueOf((Long) v) : (BigDecimal) v;
            else if (p instanceof String[]) ((String[]) p)[0] = (String) v;
            else ((Object[]) p)[0] = v;
            return;
        }
        PArr a = (PArr) p;
        if (a.l != null) a.l[j] = v instanceof BigDecimal ? ((BigDecimal) v).longValue() : (Long) v;
        else if (a.d != null) a.d[j] = (Double) v;
        else if (a.b != null) a.b[j] = v instanceof Long ? BigDecimal.valueOf((Long) v) : (BigDecimal) v;
        else if (a.o != null) a.o[j] = v;
        else a.s[j] = (String) v;
    }

    static void decodeOne(byte[] r, int[] pos, String it, Object p, int j, CharMap cm) {
        char k = it.charAt(0);
        String spec = it.substring(1);
        int at = pos[0];
        switch (k) {
            case 'B': {
                int n = Integer.parseInt(spec);
                long x = 0;
                for (int i = 0; i < n; i++) x = (x << 8) | byteAt(r, at + i);
                if (n < 8) x = (x << (64 - 8 * n)) >> (64 - 8 * n);
                store(p, j, x);
                pos[0] += n;
                break;
            }
            case 'W': {
                // UNSIGNED FIXED BINARY: no sign
                int n = Integer.parseInt(spec);
                long x = 0;
                for (int i = 0; i < n; i++) x = (x << 8) | byteAt(r, at + i);
                store(p, j, x);
                pos[0] += n;
                break;
            }
            case 'A': {
                int n = Integer.parseInt(spec);
                long x = 0;
                for (int i = 0; i < n; i++) x = (x << 8) | byteAt(r, at + i);
                store(p, j, Ptrs.fromBytes(x));
                pos[0] += n;
                break;
            }
            case 'K': {
                String[] nq = spec.split("\\.");
                int n = Integer.parseInt(nq[0]), q = Integer.parseInt(nq[1]);
                long x = 0;
                for (int i = 0; i < n; i++) x = (x << 8) | byteAt(r, at + i);
                if (n < 8) x = (x << (64 - 8 * n)) >> (64 - 8 * n);
                BigDecimal f = BigDecimal.valueOf(2).pow(Math.abs(q));
                BigDecimal d = q >= 0 ? new BigDecimal(x).divide(f).setScale(q) : new BigDecimal(x).multiply(f);
                store(p, j, d);
                pos[0] += n;
                break;
            }
            case 'U': {
                int n = Integer.parseInt(spec);
                int len = Math.min((byteAt(r, at) << 8) | byteAt(r, at + 1), n);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < len; i++) sb.append((byteAt(r, at + 2 + i / 8) >> (7 - i % 8) & 1) == 1 ? '1' : '0');
                store(p, j, sb.toString());
                pos[0] += 2 + (n + 7) / 8;
                break;
            }
            case 'P': {
                String[] pq = spec.split("\\.");
                int prec = Integer.parseInt(pq[0]), scale = Integer.parseInt(pq[1]);
                int nb = (prec + 2) / 2;
                StringBuilder digits = new StringBuilder();
                int sign = 0xC;
                boolean bad = false;
                for (int i = 0; i < nb; i++) {
                    int b = byteAt(r, at + i);
                    int hi = b >> 4, lo = b & 0xF;
                    if (hi > 9) bad = true;
                    digits.append((char) ('0' + Math.min(hi, 9)));
                    if (i == nb - 1) sign = lo;
                    else {
                        if (lo > 9) bad = true;
                        digits.append((char) ('0' + Math.min(lo, 9)));
                    }
                }
                if (sign < 0xA) bad = true;
                if (bad) {
                    // VALID notes it and reads 0; otherwise CONVERSION
                    if (!RTX.validNote()) throw RT.signal("CONVERSION", "a record holds invalid packed decimal data for a FIXED DECIMAL field");
                    digits.setLength(0);
                    digits.append('0');
                }
                BigDecimal d = new BigDecimal(new BigInteger(digits.toString()), scale);
                if (sign == 0xD || sign == 0xB) d = d.negate();
                if (scale == 0 && p instanceof long[] || (p instanceof PArr && ((PArr) p).l != null)) store(p, j, d.longValue());
                else store(p, j, d);
                pos[0] += nb;
                break;
            }
            case 'E': {
                int n = Integer.parseInt(spec);
                int nb = n == 4 ? 4 : 8;
                long bits = 0;
                for (int i = 0; i < nb; i++) bits = (bits << 8) | byteAt(r, at + i);
                double d = hexadec ? HexFloat.decode(bits, nb) : nb == 4 ? Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
                store(p, j, d);
                pos[0] += n;
                break;
            }
            case 'C': {
                int n = Integer.parseInt(spec);
                if (n < 0) n = ((String) elemOf(p, j)).length();
                store(p, j, cm.chars(r, at, n));
                pos[0] += n;
                break;
            }
            case 'Q': {
                Pic pc = RT.fmtPic(it);
                String chars = cm.chars(r, at, pc.len);
                // VALID notes bad data and reads 0; otherwise CONVERSION
                String t = RTX.validating() && !pc.valid(chars) && RTX.validNote() ? "0" : pc.deedit(chars);
                store(p, j, pc.kind == Pic.Kind.FLOAT ? (Object) Double.parseDouble(t) : new BigDecimal(t));
                pos[0] += pc.len;
                break;
            }
            case 'G': case 'J': {
                int n = Integer.parseInt(spec), from = at, len = n;
                if (n < 0) n = len = ((String) elemOf(p, j)).length();
                if (k == 'J') {
                    len = at + 1 >= r.length ? 0 : Math.min(byteAt(r, at) << 8 | byteAt(r, at + 1), n);
                    from += 2;
                }
                StringBuilder sb = new StringBuilder(len);
                for (int i = 0; i < len; i++) sb.append((char) (byteAt(r, from + 2 * i) << 8 | byteAt(r, from + 2 * i + 1)));
                store(p, j, sb.toString());
                pos[0] += 2 * n + (k == 'J' ? 2 : 0);
                break;
            }
            case 'Y': {
                int n = Integer.parseInt(spec), len = 0;
                StringBuilder sb = new StringBuilder();
                while (len < n && at + 2 * len + 1 < r.length) {
                    char c = (char) (byteAt(r, at + 2 * len) << 8 | byteAt(r, at + 2 * len + 1));
                    if (c == 0) break;
                    sb.append(c);
                    len++;
                }
                store(p, j, sb.toString());
                pos[0] += 2 * n + 2;
                break;
            }
            case 'Z': {
                int n = Integer.parseInt(spec);
                int len = 0;
                while (len < n && at + len < r.length && r[at + len] != 0) len++;
                store(p, j, cm.chars(r, at, len));
                pos[0] += n + 1;
                break;
            }
            case 'V': {
                int n = Integer.parseInt(spec);
                int len = (byteAt(r, at) << 8 | byteAt(r, at + 1));
                if (at + 1 >= r.length) len = 0;
                if (len > n) len = n;
                store(p, j, cm.chars(r, at + 2, len));
                pos[0] += n + 2;
                break;
            }
            case 'R': case 'D': case 'N': {
                int n = Integer.parseInt(spec);
                store(p, j, ucharString(r, at, k, n));
                pos[0] += size(it);
                break;
            }
            case 'L': {
                int n = Integer.parseInt(spec);
                store(p, j, cm.chars(r, 0, Math.min(r.length, n)));
                pos[0] = Math.min(r.length, n);
                break;
            }
            case 'T': {
                int n = Integer.parseInt(spec);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < n; i++) sb.append((byteAt(r, at + i / 8) >> (7 - i % 8) & 1) == 1 ? '1' : '0');
                store(p, j, sb.toString());
                pos[0] += (n + 7) / 8;
                break;
            }
            default: throw new IllegalStateException("layout " + it);
        }
    }
}
