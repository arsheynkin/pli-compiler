package pli.runtime;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** A COMPLEX value: an immutable pair of doubles (real and imaginary parts). */
public final class Cplx {
    public final double re, im;

    public static final Cplx ZERO = new Cplx(0, 0);

    public Cplx(double re, double im) {
        this.re = re;
        this.im = im;
    }

    static Cplx of(Object o) {
        if (o == null) return ZERO;
        return (Cplx) o;
    }

    Cplx add(Cplx b) { return new Cplx(re + b.re, im + b.im); }

    Cplx sub(Cplx b) { return new Cplx(re - b.re, im - b.im); }

    Cplx mul(Cplx b) { return new Cplx(re * b.re - im * b.im, re * b.im + im * b.re); }

    Cplx div(Cplx b) {
        if (b.re == 0 && b.im == 0) throw RT.signal("ZERODIVIDE", "complex division by zero");
        // Smith's algorithm: avoids overflow for large operands
        if (Math.abs(b.re) >= Math.abs(b.im)) {
            double r = b.im / b.re, d = b.re + b.im * r;
            return new Cplx((re + im * r) / d, (im - re * r) / d);
        }
        double r = b.re / b.im, d = b.re * r + b.im;
        return new Cplx((re * r + im) / d, (im * r - re) / d);
    }

    double abs() { return Math.hypot(re, im); }

    double arg() { return Math.atan2(im, re); }

    Cplx exp() {
        double m = Math.exp(re);
        return new Cplx(m * Math.cos(im), m * Math.sin(im));
    }

    Cplx log() {
        if (re == 0 && im == 0) throw RT.signal("ERROR", "LOG of complex zero");
        return new Cplx(Math.log(abs()), arg());
    }

    Cplx sqrt() {
        if (re == 0 && im == 0) return ZERO;
        double m = abs();
        double a = Math.sqrt((m + Math.abs(re)) / 2);
        // principal root: real part >= 0
        if (re >= 0) return new Cplx(a, im / (2 * a));
        return new Cplx(Math.abs(im) / (2 * a), Math.copySign(a, im));
    }

    Cplx pow(Cplx b) {
        if (b.im == 0 && b.re == Math.rint(b.re) && Math.abs(b.re) <= 1024) {
            // integer powers by repeated multiplication: exact for small values
            long n = (long) b.re;
            Cplx r = new Cplx(1, 0), x = this;
            long k = Math.abs(n);
            while (k > 0) {
                if ((k & 1) != 0) r = r.mul(x);
                x = x.mul(x);
                k >>= 1;
            }
            return n < 0 ? new Cplx(1, 0).div(r) : r;
        }
        if (re == 0 && im == 0) {
            if (b.re > 0) return ZERO;
            throw RT.signal("ERROR", "complex zero raised to a power whose real part is not positive");
        }
        return log().mul(b).exp();
    }

    Cplx sin() { return new Cplx(Math.sin(re) * Math.cosh(im), Math.cos(re) * Math.sinh(im)); }

    Cplx cos() { return new Cplx(Math.cos(re) * Math.cosh(im), -Math.sin(re) * Math.sinh(im)); }

    Cplx sinh() { return new Cplx(Math.sinh(re) * Math.cos(im), Math.cosh(re) * Math.sin(im)); }

    Cplx cosh() { return new Cplx(Math.cosh(re) * Math.cos(im), Math.sinh(re) * Math.sin(im)); }

    /** truncate both parts to scale decimal digits (COMPLEX FIXED) */
    Cplx fix(int scale) {
        return new Cplx(trunc(re, scale), trunc(im, scale));
    }

    private static double trunc(double v, int scale) {
        if (Double.isNaN(v) || Double.isInfinite(v)) throw RT.signal("FIXEDOVERFLOW", "complex part " + v);
        return BigDecimal.valueOf(v).setScale(scale, RoundingMode.DOWN).doubleValue();
    }

    /** the character form: re+imI (COMPLEX FLOAT with prec digits) */
    String format(int prec) {
        String r = RT.fmtD(re, prec);
        String i = RT.fmtD(Math.abs(im), prec);
        return r + (im < 0 || (im == 0 && 1 / im < 0) ? "-" : "+") + i + "I";
    }

    /** the character form of a COMPLEX FIXED value with scale decimal digits */
    String formatFixed(int scale) {
        BigDecimal r = BigDecimal.valueOf(re).setScale(Math.max(scale, 0), RoundingMode.DOWN);
        BigDecimal i = BigDecimal.valueOf(im).setScale(Math.max(scale, 0), RoundingMode.DOWN);
        return r.toPlainString() + (i.signum() < 0 ? "-" : "+") + i.abs().toPlainString() + "I";
    }

    /** a character string as a complex value: 3, 2.5I, 1+2I, -1.5E2-3I */
    static Cplx parse(String s) {
        String t = s.trim().toUpperCase();
        if (t.isEmpty()) return ZERO;
        try {
            if (!t.endsWith("I")) return new Cplx(Double.parseDouble(t), 0);
            String body = t.substring(0, t.length() - 1).replace(" ", "");
            int split = -1;
            for (int k = body.length() - 1; k > 0; k--) {
                char c = body.charAt(k);
                if ((c == '+' || c == '-') && body.charAt(k - 1) != 'E') {
                    split = k;
                    break;
                }
            }
            if (split < 0) return new Cplx(0, body.isEmpty() || body.equals("+") ? 1 : body.equals("-") ? -1 : Double.parseDouble(body));
            String r = body.substring(0, split), i = body.substring(split);
            double iv = i.equals("+") ? 1 : i.equals("-") ? -1 : Double.parseDouble(i);
            return new Cplx(Double.parseDouble(r), iv);
        } catch (NumberFormatException e) {
            throw RT.conv(s, "COMPLEX");
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Cplx && ((Cplx) o).re == re && ((Cplx) o).im == im;
    }

    @Override
    public int hashCode() { return Double.hashCode(re) * 31 + Double.hashCode(im); }

    @Override
    public String toString() { return format(16); }
}
