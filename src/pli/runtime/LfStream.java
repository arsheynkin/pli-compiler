package pli.runtime;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;

/**
 * A PrintStream whose println ends lines with '\n' on every platform, as PUT does: on Windows, Java's own
 * println would end them with "\r\n", and a program's messages and its output would end lines differently.
 */
public final class LfStream extends PrintStream {
    public LfStream(OutputStream out, boolean autoFlush, Charset cs) {
        super(out, autoFlush, cs);
    }

    /** where lines do not end with '\n' (Windows): System.err (and, unless keepOut, System.out) become LfStreams */
    public static void install(boolean keepOut) {
        if (System.lineSeparator().equals("\n")) return;
        if (!(System.err instanceof LfStream))
            System.setErr(new LfStream(new FileOutputStream(FileDescriptor.err), true, charset("stderr.encoding")));
        if (!keepOut && !(System.out instanceof LfStream))
            System.setOut(new LfStream(new FileOutputStream(FileDescriptor.out), true, charset("stdout.encoding")));
    }

    /** the charset Java gives the console stream (Java 19+ has the property; else sun.*, else the default) */
    private static Charset charset(String prop) {
        String n = System.getProperty(prop, System.getProperty("sun." + prop));
        try {
            if (n != null) return Charset.forName(n);
        } catch (RuntimeException e) {
            // an unknown name: the default
        }
        return Charset.defaultCharset();
    }

    private void line(String s) {
        synchronized (this) {
            print(s);
            print('\n');
        }
    }

    @Override public void println() { print('\n'); }
    @Override public void println(boolean x) { line(String.valueOf(x)); }
    @Override public void println(char x) { line(String.valueOf(x)); }
    @Override public void println(int x) { line(String.valueOf(x)); }
    @Override public void println(long x) { line(String.valueOf(x)); }
    @Override public void println(float x) { line(String.valueOf(x)); }
    @Override public void println(double x) { line(String.valueOf(x)); }
    @Override public void println(char[] x) { line(new String(x)); }
    @Override public void println(String x) { line(String.valueOf(x)); }
    @Override public void println(Object x) { line(String.valueOf(x)); }
}
