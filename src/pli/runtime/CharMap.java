package pli.runtime;

/**
 * How characters are held as bytes: in overlays (UNSPEC, a structure over a CHARACTER buffer), in
 * records, and in the files of a CHARSET. ASCII holds a character as its Latin-1 byte; the EBCDIC
 * code pages hold it as IBM's byte for it (code page 037, 1047 or 500). Each table is one to one
 * over the 256 Latin-1 characters, so a record read into a CHARACTER variable and overlaid by a
 * structure gives back its exact bytes, binary and packed fields included.
 */
public final class CharMap {
    /** Latin-1: a character is its own byte */
    public static final CharMap ASCII = new CharMap("ASCII", null);
    public static final CharMap EBCDIC037 = new CharMap("EBCDIC (code page 037)",
            "000102039C09867F978D8E0B0C0D0E0F101112139D8508871819928F1C1D1E1F80818283840A171B88898A8B8C050607909116939495960498999A9B14159E1A" +
            "20A0E2E4E0E1E3E5E7F1A22E3C282B7C26E9EAEBE8EDEEEFECDF21242A293BAC2D2FC2C4C0C1C3C5C7D1A62C255F3E3FF8C9CACBC8CDCECFCC603A2340273D22" +
            "D8616263646566676869ABBBF0FDFEB1B06A6B6C6D6E6F707172AABAE6B8C6A4B57E737475767778797AA1BFD0DDDEAE5EA3A5B7A9A7B6BCBDBE5B5DAFA8B4D7" +
            "7B414243444546474849ADF4F6F2F3F57D4A4B4C4D4E4F505152B9FBFCF9FAFF5CF7535455565758595AB2D4D6D2D3D530313233343536373839B3DBDCD9DA9F");
    public static final CharMap EBCDIC1047 = new CharMap("EBCDIC (code page 1047)",
            "000102039C09867F978D8E0B0C0D0E0F101112139D0A08871819928F1C1D1E1F808182838485171B88898A8B8C050607909116939495960498999A9B14159E1A" +
            "20A0E2E4E0E1E3E5E7F1A22E3C282B7C26E9EAEBE8EDEEEFECDF21242A293B5E2D2FC2C4C0C1C3C5C7D1A62C255F3E3FF8C9CACBC8CDCECFCC603A2340273D22" +
            "D8616263646566676869ABBBF0FDFEB1B06A6B6C6D6E6F707172AABAE6B8C6A4B57E737475767778797AA1BFD05BDEAEACA3A5B7A9A7B6BCBDBEDDA8AF5DB4D7" +
            "7B414243444546474849ADF4F6F2F3F57D4A4B4C4D4E4F505152B9FBFCF9FAFF5CF7535455565758595AB2D4D6D2D3D530313233343536373839B3DBDCD9DA9F");
    public static final CharMap EBCDIC500 = new CharMap("EBCDIC (code page 500)",
            "000102039C09867F978D8E0B0C0D0E0F101112139D8508871819928F1C1D1E1F80818283840A171B88898A8B8C050607909116939495960498999A9B14159E1A" +
            "20A0E2E4E0E1E3E5E7F15B2E3C282B2126E9EAEBE8EDEEEFECDF5D242A293B5E2D2FC2C4C0C1C3C5C7D1A62C255F3E3FF8C9CACBC8CDCECFCC603A2340273D22" +
            "D8616263646566676869ABBBF0FDFEB1B06A6B6C6D6E6F707172AABAE6B8C6A4B57E737475767778797AA1BFD0DDDEAEA2A3A5B7A9A7B6BCBDBEAC7CAFA8B4D7" +
            "7B414243444546474849ADF4F6F2F3F57D4A4B4C4D4E4F505152B9FBFCF9FAFF5CF7535455565758595AB2D4D6D2D3D530313233343536373839B3DBDCD9DA9F");

    /** the representation of characters in storage: ASCII, or EBCDIC with DEFAULT(EBCDIC) */
    static volatile CharMap rep = ASCII;
    /** the code page DEFAULT(EBCDIC) or CODEPAGE(n) asked for (1140 holds the same characters as 037 here) */
    static volatile int repPage = 819;

    public final String name;
    /** byte -> character, and character (0-255) -> byte; null for Latin-1 */
    private final char[] toChar;
    private final byte[] toByte;

    private CharMap(String name, String hex) {
        this.name = name;
        if (hex == null) {
            toChar = null;
            toByte = null;
            return;
        }
        toChar = new char[256];
        toByte = new byte[256];
        for (int i = 0; i < 256; i++) {
            char c = (char) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
            toChar[i] = c;
            toByte[c] = (byte) i;
        }
    }

    /** the code page an option names: 37 (or 1140), 1047, 500 (or 1148); null if it is not one of them */
    public static CharMap codePage(int n) {
        switch (n) {
            case 37: case 1140: return EBCDIC037;
            case 1047: return EBCDIC1047;
            case 500: case 1148: return EBCDIC500;
            default: return null;
        }
    }

    public boolean ascii() { return toChar == null; }

    /** the representation in storage */
    public static CharMap rep() { return rep; }

    /** DEFAULT(EBCDIC) or DEFAULT(ASCII), set when the program starts */
    public static void setRep(CharMap m) { rep = m; }

    /** text in this code page: lines end at NL or LF ('15'X or '25'X in EBCDIC) */
    java.io.Reader reader(java.io.InputStream in) {
        java.io.InputStream b = in instanceof java.io.BufferedInputStream ? in : new java.io.BufferedInputStream(in);
        return new java.io.Reader() {
            @Override
            public int read(char[] buf, int off, int len) throws java.io.IOException {
                int n = 0;
                while (n < len) {
                    if (n > 0 && b.available() <= 0) break;
                    int x = b.read();
                    if (x < 0) return n == 0 ? -1 : n;
                    char c = toChar(x);
                    buf[off + n++] = c == '\u0085' ? '\n' : c;
                }
                return n;
            }

            @Override
            public void close() throws java.io.IOException { b.close(); }
        };
    }

    /** text in this code page; a new line is written as NL ('15'X in EBCDIC), as z/OS writes it */
    java.io.Writer writer(java.io.OutputStream out) {
        java.io.OutputStream b = new java.io.BufferedOutputStream(out);
        int nl = toByte('\u0085');
        return new java.io.Writer() {
            @Override
            public void write(char[] buf, int off, int len) throws java.io.IOException {
                for (int i = off; i < off + len; i++) b.write(buf[i] == '\n' ? nl : toByte(buf[i]));
            }

            @Override
            public void flush() throws java.io.IOException { b.flush(); }

            @Override
            public void close() throws java.io.IOException { b.close(); }
        };
    }

    public int toByte(char c) {
        if (c > 255) c = '?';
        return toByte == null ? c : toByte[c] & 0xFF;
    }

    public char toChar(int b) {
        b &= 0xFF;
        return toChar == null ? (char) b : toChar[b];
    }

    public byte[] bytes(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) b[i] = (byte) toByte(s.charAt(i));
        return b;
    }

    public String chars(byte[] b, int at, int n) {
        char[] c = new char[n];
        for (int i = 0; i < n; i++) c[i] = at + i < b.length ? toChar(b[at + i]) : ' ';
        return new String(c);
    }

    /** the bytes b, held in map from, as they are held in map to */
    public static byte[] translate(byte[] b, CharMap from, CharMap to) {
        if (from == to) return b;
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = (byte) to.toByte(from.toChar(b[i]));
        return r;
    }
}
