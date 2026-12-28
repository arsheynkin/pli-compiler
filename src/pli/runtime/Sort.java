package pli.runtime;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PLISRTA, PLISRTB, PLISRTC and PLISRTD: IBM's interface to DFSORT, done here in memory.
 *
 * <p>The records come from the file SORTIN or from an E15 procedure, and go to the file SORTOUT
 * or to an E35 procedure. A data set prefix replaces SORT in those names. The files are found as
 * other files are: DD_SORTIN and DD_SORTOUT, or the files sortin and sortout. The sort is stable
 * (EQUALS). The return code is 0, or 16 when the sort failed; the reason is written to stderr, as
 * DFSORT writes its messages.
 *
 * <p>Records are bytes (a CHARACTER string's characters are bytes, as in record I/O). As in
 * DFSORT, a field of a varying-length record (TYPE=V) counts the 4-byte record descriptor word,
 * so the first byte of data is at position 5.
 */
public final class Sort {
    /** a sort field: its start (from 0) and length in bytes, its format, and whether it is descending */
    private record Field(int start, int len, String form, boolean desc) {}

    private static final class Failed extends RuntimeException {
        Failed(String msg) { super(msg, null, false, false); }
    }

    /** E15 procedures running (an E15 that ends without RETURN after PLIRETC(8) throws NoRecord) */
    static int inE15;

    static final class NoRecord extends RuntimeException {
        NoRecord() { super(null, null, false, false); }
    }

    private final String fn;
    private final List<Field> fields = new ArrayList<>();
    private boolean copy, variable;
    private int length = -1;
    private long skip, stopAfter = -1;

    private Sort(String fn) { this.fn = fn; }

    /**
     * Run the sort; the result is the return code. e15 gives the records (or null: read SORTIN),
     * e35 takes them (or null: write SORTOUT); e35Len is the length of E35's CHAR(n) parameter, or -1.
     */
    public static long run(String sortStmt, String recordStmt, Object e15, Object e35, int e35Len, String prefix, String fn) {
        Sort s = new Sort(fn);
        String pre = prefix == null || prefix.isBlank() ? "SORT" : prefix.trim().toUpperCase(Locale.ROOT);
        try {
            s.parseSort(sortStmt);
            s.parseRecord(recordStmt);
            List<byte[]> recs = e15 == null ? s.readFile(pre + "IN") : s.fromE15(e15);
            if (recs == null) return 16;
            if (!s.copy) recs.sort(s::compare); // List.sort is stable: EQUALS
            return e35 == null ? s.writeFile(pre + "OUT", recs) : s.toE35(e35, e35Len, recs);
        } catch (Failed f) {
            message(fn + ": " + f.getMessage() + "; the sort failed (return code 16)");
            return 16;
        }
    }

    static void message(String msg) {
        RT.OUT.lock();
        try {
            if (RT.SYSPRINT.col > 0) RT.SYSPRINT.skipAbsorb = true; // the next SKIP is already done
            RT.finish();
            System.err.println("PL/I: " + msg);
            System.err.flush();
        } finally {
            RT.OUT.unlock();
        }
    }

    // ------------------------------------------------------------------ statements

    /** ' SORT FIELDS=(start,length,format,A|D,...)[,FORMAT=f][,EQUALS][,SKIPREC=n][,STOPAFT=n]... ' */
    private void parseSort(String st) {
        String t = st.trim().toUpperCase(Locale.ROOT);
        if (!t.startsWith("SORT") || t.length() > 4 && !Character.isWhitespace(t.charAt(4)))
            throw new Failed("the SORT statement must start with SORT, as in ' SORT FIELDS=(1,10,CH,A) ': '" + st + "'");
        List<String> opts = split(t.substring(4).trim(), st);
        String format = null;
        List<String> spec = null;
        for (String o : opts) {
            int eq = o.indexOf('=');
            String k = (eq < 0 ? o : o.substring(0, eq)).trim(), v = eq < 0 ? "" : o.substring(eq + 1).trim();
            switch (k) {
                case "FIELDS": case "FIELD":
                    if (v.equals("COPY") || v.equals("(COPY)")) copy = true;
                    else if (v.startsWith("(") && v.endsWith(")")) spec = List.of(v.substring(1, v.length() - 1).split(",", -1));
                    else throw new Failed("FIELDS must be (start,length,format,A|D,...) or COPY, not " + v);
                    break;
                case "FORMAT": format = v; break;
                case "SKIPREC": skip = number(v, "SKIPREC"); break;
                case "STOPAFT": stopAfter = number(v, "STOPAFT"); break;
                default: break; // EQUALS, NOEQUALS, SIZE, FILSZ, CKPT, DYNALLOC, ...: no effect here
            }
        }
        if (copy) return;
        if (spec == null) throw new Failed("the SORT statement has no FIELDS=(...): '" + st + "'");
        int per = format != null ? 3 : 4;
        if (format == null && spec.size() % 4 != 0 && spec.size() % 3 == 0)
            throw new Failed("FIELDS=(" + String.join(",", spec) + ") gives no format for its fields: give each one"
                    + " (as in 1,10,CH,A) or add FORMAT=CH");
        if (spec.size() % per != 0)
            throw new Failed("FIELDS=(" + String.join(",", spec) + ") must be groups of start,length," + (per == 4 ? "format," : "") + "A|D");
        for (int i = 0; i < spec.size(); i += per) {
            String sp = spec.get(i).trim(), ln = spec.get(i + 1).trim();
            String form = per == 4 ? spec.get(i + 2).trim() : format, seq = spec.get(i + per - 1).trim();
            if (sp.contains(".") || ln.contains("."))
                throw new Failed("the field " + sp + "," + ln + " gives a bit position; fields must start and end on bytes here");
            int start = (int) number(sp, "a field's start"), len = (int) number(ln, "a field's length");
            if (start < 1 || len < 1) throw new Failed("a field's start and length must be at least 1, not " + sp + "," + ln);
            switch (form) {
                case "CH": case "AC": case "BI": case "FI": case "PD": case "ZD": case "FS": case "CSF": break;
                default: throw new Failed("the format " + form + " is not supported (CH, AC, BI, FI, PD, ZD and FS are)");
            }
            if ((form.equals("FI") || form.equals("PD") || form.equals("ZD") || form.equals("FS") || form.equals("CSF")) && len > 32)
                throw new Failed("a " + form + " field can be at most 32 bytes long, not " + len);
            if (!seq.equals("A") && !seq.equals("D"))
                throw new Failed("a field's order must be A (ascending) or D (descending), not " + seq
                        + (seq.equals("E") ? " (PL/I cannot give a sequence of its own)" : ""));
            fields.add(new Field(start - 1, len, form, seq.equals("D")));
        }
    }

    /** ' RECORD TYPE=F|V[,LENGTH=(n,...)] ' */
    private void parseRecord(String st) {
        String t = st.trim().toUpperCase(Locale.ROOT);
        if (!t.startsWith("RECORD") || t.length() > 6 && !Character.isWhitespace(t.charAt(6)))
            throw new Failed("the RECORD statement must start with RECORD, as in ' RECORD TYPE=F,LENGTH=(80) ': '" + st + "'");
        String type = null;
        for (String o : split(t.substring(6).trim(), st)) {
            int eq = o.indexOf('=');
            String k = (eq < 0 ? o : o.substring(0, eq)).trim(), v = eq < 0 ? "" : o.substring(eq + 1).trim();
            if (k.equals("TYPE")) type = v;
            else if (k.equals("LENGTH")) {
                if (v.startsWith("(") && v.endsWith(")")) v = v.substring(1, v.length() - 1);
                String l1 = v.split(",", -1)[0].trim();
                if (!l1.isEmpty()) length = (int) number(l1, "LENGTH");
            }
        }
        if (type == null) throw new Failed("the RECORD statement needs TYPE=F or TYPE=V: '" + st + "'");
        switch (type) {
            case "F": case "FB": variable = false; break;
            case "V": case "VB": case "D": variable = true; break;
            default: throw new Failed("the record type must be F (fixed length) or V (varying length), not " + type);
        }
        if (length > 32767 || length == 0) throw new Failed("LENGTH must be from 1 to 32767, not " + length);
        if (variable && length >= 0 && length <= 4)
            throw new Failed("LENGTH=" + length + " is too short for TYPE=V: it counts the 4-byte record descriptor word");
    }

    /** the options of a statement, split at the commas outside parentheses */
    private static List<String> split(String s, String st) {
        List<String> r = new ArrayList<>();
        int depth = 0;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            if (c == ')') depth--;
            if (Character.isWhitespace(c)) {
                if (depth == 0) {
                    if (!s.substring(i).isBlank()) break; // comments may follow the options after a blank
                    continue;
                }
                continue;
            }
            if (c == ',' && depth == 0) {
                r.add(sb.toString());
                sb.setLength(0);
            } else sb.append(c);
        }
        if (depth != 0) throw new Failed("unbalanced parentheses in '" + st + "'");
        if (sb.length() > 0) r.add(sb.toString());
        return r;
    }

    private static long number(String v, String what) {
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new Failed(what + " must be a number, not " + v);
        }
    }

    // ------------------------------------------------------------------ records

    /** a record's bytes: its characters as they are held in storage (EBCDIC with DEFAULT(EBCDIC)) */
    private static byte[] bytes(String s) { return CharMap.rep.bytes(s); }

    private static String chars(byte[] b) { return CharMap.rep.chars(b, 0, b.length); }

    /** a record as it is sorted: fixed-length ones padded or cut to LENGTH (if given) */
    private byte[] fit(byte[] b) {
        if (variable || length < 0 || b.length == length) return b;
        byte[] x = java.util.Arrays.copyOf(b, length);
        if (b.length < length) java.util.Arrays.fill(x, b.length, length, (byte) ' ');
        return x;
    }

    /** fixed-length records without LENGTH: padded to the longest */
    private List<byte[]> padded(List<byte[]> recs) {
        if (variable || length >= 0) return recs;
        int max = 0;
        for (byte[] b : recs) max = Math.max(max, b.length);
        length = max;
        List<byte[]> r = new ArrayList<>(recs.size());
        for (byte[] b : recs) r.add(fit(b));
        return r;
    }

    private boolean take(long n) {
        return n >= skip && (stopAfter < 0 || n - skip < stopAfter);
    }

    private List<byte[]> readFile(String dd) {
        PFile f = new PFile(dd, false);
        f.declared = PFile.RECORD | PFile.INPUT | PFile.SEQUENTIAL;
        f.env = !variable && length > 0 ? "RECSIZE(" + length + ")" : "";
        f.quietEnd = true;
        try {
            f.open(0, null, 0, 0);
        } catch (PLIError e) {
            throw new Failed(e.getMessage());
        }
        List<byte[]> recs = new ArrayList<>();
        try {
            for (long n = 0; ; n++) {
                byte[] b = f.read(null, null);
                if (b == null || stopAfter >= 0 && n - skip >= stopAfter) break;
                // a text file holds ASCII: its records are compared as the program holds them (EBCDIC with DEFAULT(EBCDIC))
                if (take(n)) recs.add(fit(CharMap.translate(b, f.recordMap(), CharMap.rep)));
            }
        } finally {
            f.close();
        }
        return padded(recs);
    }

    private List<byte[]> fromE15(Object e15) {
        List<byte[]> recs = new ArrayList<>();
        for (long n = 0; ; n++) {
            RTX.retcode = 0;
            Object r;
            inE15++;
            try {
                r = RT.callEntry(e15, new Object[0], "the E15 procedure of " + fn);
            } catch (NoRecord x) {
                r = null;
            } finally {
                inE15--;
            }
            int rc = RTX.retcode;
            if (rc == 8) break;
            if (rc == 16) {
                message(fn + ": the E15 procedure ended the sort with return code 16 (the sort failed)");
                return null;
            }
            if (rc != 12)
                throw RT.signal("ERROR", fn + ": the E15 procedure set the return code " + rc + "; it must call PLIRETC(12)"
                        + " to give a record, PLIRETC(8) when there are no more, or PLIRETC(16) to end the sort");
            if (!(r instanceof String))
                throw RT.signal("ERROR", fn + ": the E15 procedure must return each record as a CHARACTER string");
            if (stopAfter >= 0 && n - skip >= stopAfter) continue; // DFSORT still calls E15 to the end
            if (take(n)) recs.add(fit(bytes((String) r)));
        }
        return padded(recs);
    }

    private long writeFile(String dd, List<byte[]> recs) {
        PFile f = new PFile(dd, false);
        f.declared = PFile.RECORD | PFile.OUTPUT | PFile.SEQUENTIAL;
        f.env = !variable && length > 0 ? "RECSIZE(" + length + ")" : "";
        try {
            f.open(0, null, 0, 0);
        } catch (PLIError e) {
            throw new Failed(e.getMessage());
        }
        try {
            for (byte[] b : recs) f.write(CharMap.translate(b, CharMap.rep, f.recordMap()), null);
        } finally {
            f.close();
        }
        return 0;
    }

    private long toE35(Object e35, int e35Len, List<byte[]> recs) {
        for (byte[] b : recs) {
            String s = chars(b);
            if (e35Len >= 0) s = RT.fitChar(s, e35Len);
            RTX.retcode = 0;
            RT.callEntry(e35, new Object[] {new String[] {s}}, "the E35 procedure of " + fn);
            int rc = RTX.retcode;
            if (rc == 16) {
                message(fn + ": the E35 procedure ended the sort with return code 16 (the sort failed)");
                return 16;
            }
            if (rc != 4)
                throw RT.signal("ERROR", fn + ": the E35 procedure set the return code " + rc + "; it must call PLIRETC(4)"
                        + " to take the next record, or PLIRETC(16) to end the sort");
        }
        return 0;
    }

    // ------------------------------------------------------------------ comparing

    private int compare(byte[] a, byte[] b) {
        for (Field f : fields) {
            int c = compare(f, a, b);
            if (c != 0) return f.desc ? -c : c;
        }
        return 0;
    }

    /** byte i of a record as the sort sees it: varying-length records start with the 4-byte RDW */
    private int at(byte[] r, int i, int pad) {
        if (variable) {
            int n = r.length + 4;
            if (i < 4) return i == 0 ? n >> 8 & 0xFF : i == 1 ? n & 0xFF : 0;
            i -= 4;
        }
        return i < r.length ? r[i] & 0xFF : pad;
    }

    private int compare(Field f, byte[] a, byte[] b) {
        switch (f.form) {
            case "CH": case "AC": case "BI": {
                CharMap m = CharMap.rep;
                boolean ac = f.form.equals("AC") && !m.ascii();
                int pad = f.form.equals("BI") ? 0 : m.toByte(' ');
                for (int i = f.start; i < f.start + f.len; i++) {
                    int x = at(a, i, pad), y = at(b, i, pad);
                    if (ac) { // AC: in ASCII order, whatever the code page of the data
                        x = m.toChar(x);
                        y = m.toChar(y);
                    }
                    int c = Integer.compare(x, y);
                    if (c != 0) return c;
                }
                return 0;
            }
            case "FI": {
                int c = Integer.compare((byte) at(a, f.start, 0), (byte) at(b, f.start, 0)); // the sign byte
                if (c != 0) return c;
                for (int i = f.start + 1; i < f.start + f.len; i++) {
                    c = Integer.compare(at(a, i, 0), at(b, i, 0));
                    if (c != 0) return c;
                }
                return 0;
            }
            default:
                return value(f, a).compareTo(value(f, b));
        }
    }

    /** the value of a decimal field: packed (PD), zoned (ZD) or with a sign character (FS) */
    private BigInteger value(Field f, byte[] r) {
        StringBuilder d = new StringBuilder();
        boolean neg = false;
        int end = f.start + f.len;
        switch (f.form) {
            case "PD":
                for (int i = f.start; i < end; i++) {
                    int x = at(r, i, 0);
                    d.append(Math.min(x >> 4, 9));
                    if (i < end - 1) d.append(Math.min(x & 0xF, 9));
                    else neg = (x & 0xF) == 0xD || (x & 0xF) == 0xB;
                }
                break;
            case "ZD":
                boolean ascii = CharMap.rep.ascii();
                for (int i = f.start; i < end; i++) {
                    int x = at(r, i, CharMap.rep.toByte('0'));
                    if (i == end - 1 && !ascii) {
                        // EBCDIC zoned decimal: a zone of D (or B) in the last byte is negative
                        if ((x & 0xF0) == 0xD0 || (x & 0xF0) == 0xB0) neg = true;
                    } else if (i == end - 1) {
                        // the sign in the last byte: a digit, an overpunch {A-I }J-R, or (ASCII zoned) p-y negative
                        if (x == '{') x = '0';
                        else if (x == '}') { x = '0'; neg = true; }
                        else if (x >= 'A' && x <= 'I') x = '1' + x - 'A';
                        else if (x >= 'J' && x <= 'R') { x = '1' + x - 'J'; neg = true; }
                        else if (x >= 'p' && x <= 'y') { x = '0' + x - 'p'; neg = true; }
                        else if ((x & 0xF0) == 0xD0 || (x & 0xF0) == 0xB0) { x = '0' + (x & 0xF); neg = true; }
                    }
                    d.append((char) ('0' + Math.min(x & 0xF, 9)));
                }
                break;
            default: // FS, CSF: blanks, an optional leading sign, digits
                for (int i = f.start; i < end; i++) {
                    int x = CharMap.rep.toChar(at(r, i, CharMap.rep.toByte(' ')));
                    if (x == '-') neg = true;
                    else if (x >= '0' && x <= '9') d.append((char) x);
                }
        }
        BigInteger v = d.length() == 0 ? BigInteger.ZERO : new BigInteger(d.toString());
        return neg ? v.negate() : v;
    }
}
