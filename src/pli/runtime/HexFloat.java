package pli.runtime;

/**
 * IBM's hexadecimal floating point (DEFAULT(HEXADEC)), as FLOAT values are held on z/OS: a sign
 * bit, a 7-bit exponent of 16 in excess-64, and a fraction of 24 bits (short, 4 bytes) or 56 bits
 * (long, 8 bytes). A value too large for it raises OVERFLOW; one too small becomes 0.
 */
final class HexFloat {
    private HexFloat() {}

    /** the bits of d in nb bytes (4 or 8) */
    static long encode(double d, int nb) {
        int fracBits = nb == 4 ? 24 : 56;
        if (d == 0 || Double.isNaN(d)) return 0;
        long sign = d < 0 || d == 0 && 1 / d < 0 ? 1 : 0;
        double m = Math.abs(d);
        if (Double.isInfinite(m)) throw RT.signal("OVERFLOW", "a FLOAT value is too large for hexadecimal floating point");
        // 16**(e-1) <= m < 16**e: the fraction m / 16**e is in [1/16, 1)
        int e = Math.floorDiv(Math.getExponent(m), 4) + 1;
        long frac = (long) Math.rint(Math.scalb(m, fracBits - 4 * e));
        if (frac >= 1L << fracBits) {
            frac >>>= 4;
            e++;
        }
        if (frac < 1L << (fracBits - 4) && frac != 0) { // the estimate was one digit high
            frac = (long) Math.rint(Math.scalb(m, fracBits - 4 * (e - 1)));
            e--;
        }
        int exp = e + 64;
        if (exp > 127) throw RT.signal("OVERFLOW", "a FLOAT value is too large for hexadecimal floating point");
        if (exp < 0) return sign << (nb * 8 - 1);
        return sign << (nb * 8 - 1) | (long) exp << fracBits | frac;
    }

    static double decode(long bits, int nb) {
        int fracBits = nb == 4 ? 24 : 56;
        boolean neg = (bits >>> (nb * 8 - 1) & 1) == 1;
        int exp = (int) (bits >>> fracBits & 0x7F);
        long frac = bits & ((1L << fracBits) - 1);
        double d = Math.scalb((double) frac, 4 * (exp - 64) - fracBits);
        return neg ? -d : d;
    }
}
