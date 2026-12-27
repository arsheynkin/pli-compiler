package pli.playground;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * Runs the PL/I compiler in the browser playground (under CheerpJ).
 * <p>
 * Arguments: the path of plic.jar, the prefix of the files the page puts input lines in,
 * then the compiler's own arguments. Each run loads the compiler and its run-time library in a new
 * class loader, so a program starts with fresh static state, as it would in a new JVM.
 * <p>
 * Standard input comes from the page. For each line the user enters, the page adds a file
 * to CheerpJ's in-memory /str/ file system, named by the prefix and 1, 2, 3, ... (such as
 * /str/in4-1); when they end the input, it adds the prefix and "end". (/str/ has no
 * folders.) A read waits until the next file is there. Files
 * are used instead of a JavaScript native method because natives do not work in CheerpJ's
 * wasmGC mode.
 */
public final class Launcher {
    private Launcher() {}

    public static void main(String[] args) throws Throwable {
        System.setIn(new PageInput(args[1]));
        watchForStop(new File(args[1] + "stop"));
        URL jar = new File(args[0]).toURI().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar}, Launcher.class.getClassLoader())) {
            Thread.currentThread().setContextClassLoader(loader);
            Class<?> main = loader.loadClass("pli.compiler.Main");
            try {
                main.getMethod("main", String[].class).invoke(null, (Object) Arrays.copyOfRange(args, 2, args.length));
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /**
     * The page has no way to stop a running Java program, so it asks for a stop by adding a
     * file (the input prefix and "stop"). A daemon thread watches for it and ends the run
     * with exit code 130, as an interrupted program would.
     */
    private static void watchForStop(File stop) {
        Thread t = new Thread(() -> {
            try {
                while (!stop.exists()) Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
            System.out.flush();
            System.exit(130);
        }, "playground-stop");
        t.setDaemon(true);
        t.start();
    }

    /** Standard input, a line at a time from the page. A read returns at most the rest of one line. */
    static final class PageInput extends InputStream {
        private final String prefix;
        private int next = 1;
        private byte[] buf = new byte[0];
        private int pos;
        private boolean ended;

        PageInput(String prefix) {
            this.prefix = prefix;
        }

        private boolean fill() throws IOException {
            while (pos >= buf.length) {
                if (ended) return false;
                File line = new File(prefix + next);
                if (line.exists()) {
                    buf = Files.readAllBytes(line.toPath()); // the page adds the line end
                    pos = 0;
                    next++;
                } else if (new File(prefix + "end").exists()) {
                    ended = true;
                } else {
                    try {
                        Thread.sleep(40);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException();
                    }
                }
            }
            return true;
        }

        @Override
        public synchronized int read() throws IOException {
            return fill() ? buf[pos++] & 0xff : -1;
        }

        @Override
        public synchronized int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (!fill()) return -1;
            int n = Math.min(len, buf.length - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public synchronized int available() {
            return buf.length - pos;
        }

        @Override
        public void close() {}
    }
}
