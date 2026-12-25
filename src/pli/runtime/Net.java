package pli.runtime;

import java.io.*;
import java.net.*;
import java.nio.channels.UnresolvedAddressException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Network files: OPEN FILE(F) TITLE('tcp://host:port') or TITLE('tcp://:port') (wait for one
 * connection on that port), and TITLE('http://...') / TITLE('https://...') (INPUT: the body of a
 * GET request). Two files opened with the same tcp:// title share one connection, so a program
 * reads with one (INPUT) and writes with the other (OUTPUT).
 */
final class Net {
    private Net() {}

    static final Pattern TCP = Pattern.compile("(?i)tcp://(\\[[^\\]]*\\]|[^:/]*):(\\d{1,5})/?");
    static final Pattern HTTP = Pattern.compile("(?i)https?://.+");

    /** connect timeout, and how long a refused connection is retried (a server that is starting) */
    static final int CONNECT_MS = 30_000, RETRY_MS = 3_000;

    static boolean isNet(String title) {
        return title.regionMatches(true, 0, "tcp://", 0, 6) || title.regionMatches(true, 0, "http://", 0, 7)
                || title.regionMatches(true, 0, "https://", 0, 8);
    }

    /** one TCP connection, shared by the files opened with its title */
    static final class Conn {
        final String key;
        final Socket socket;
        int users;
        boolean inUsed, outUsed;

        Conn(String key, Socket socket) {
            this.key = key;
            this.socket = socket;
        }

        InputStream in() throws IOException {
            inUsed = true;
            users++;
            return new FilterInputStream(new BufferedInputStream(socket.getInputStream())) {
                @Override
                public void close() {} // the connection is closed by release()
            };
        }

        OutputStream out() throws IOException {
            outUsed = true;
            users++;
            return new FilterOutputStream(new BufferedOutputStream(socket.getOutputStream())) {
                @Override
                public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); }

                @Override
                public void close() throws IOException { flush(); }
            };
        }

        /** a file of this connection is closed: closing its output tells the other side no more is coming */
        void release(boolean output) {
            synchronized (CONNS) {
                try {
                    if (output && !socket.isClosed()) socket.shutdownOutput();
                } catch (IOException ignored) {
                    // the other side has gone
                }
                if (--users <= 0) {
                    CONNS.remove(key);
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                        // nothing more to do
                    }
                }
            }
        }
    }

    private static final Map<String, Conn> CONNS = new HashMap<>();

    /** the connection for a tcp:// title: the open one with that title, or a new one */
    static Conn tcp(String title, boolean output) throws IOException {
        Matcher m = TCP.matcher(title.trim());
        if (!m.matches())
            throw new IOException("a tcp:// title must be 'tcp://host:port' (or 'tcp://:port' to wait for a connection)");
        String host = m.group(1);
        if (host.startsWith("[")) host = host.substring(1, host.length() - 1);
        int port = Integer.parseInt(m.group(2));
        if (port > 65535 || port == 0 && !host.isEmpty()) throw new IOException("bad port " + port);
        String key = title.trim().toLowerCase(java.util.Locale.ROOT);
        synchronized (CONNS) {
            Conn c = CONNS.get(key);
            if (c != null && (output ? !c.outUsed : !c.inUsed)) return c;
            if (c != null)
                throw new IOException("the connection " + title + " is already open for " + (output ? "OUTPUT" : "INPUT")
                        + " by another file");
        }
        Socket s = host.isEmpty() || host.equals("*") ? accept(port) : connect(host, port);
        s.setTcpNoDelay(true);
        Conn c = new Conn(key, s);
        synchronized (CONNS) {
            CONNS.put(key, c);
        }
        return c;
    }

    private static Socket connect(String host, int port) throws IOException {
        long until = System.currentTimeMillis() + RETRY_MS;
        while (true) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(host, port), CONNECT_MS);
                return s;
            } catch (ConnectException e) {
                s.close();
                if (System.currentTimeMillis() >= until)
                    throw new IOException("cannot connect to " + host + ":" + port + ": " + e.getMessage());
                try {
                    Thread.sleep(100);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted while connecting to " + host + ":" + port);
                }
            } catch (UnknownHostException e) {
                s.close();
                throw new IOException("unknown host " + host);
            } catch (SocketTimeoutException e) {
                s.close();
                throw new IOException("no answer from " + host + ":" + port + " within " + CONNECT_MS / 1000 + " seconds");
            }
        }
    }

    /** tcp://:port: wait for one connection on port */
    private static Socket accept(int port) throws IOException {
        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(port));
            return ss.accept();
        } catch (BindException e) {
            throw new IOException("cannot listen on port " + port + ": " + e.getMessage());
        }
    }

    private static HttpClient client;

    /** http:// and https:// (INPUT): the body of a GET request; a status of 400 or more is an error */
    static InputStream http(String url) throws IOException {
        synchronized (Net.class) {
            if (client == null)
                client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                        .connectTimeout(Duration.ofMillis(CONNECT_MS)).version(HttpClient.Version.HTTP_1_1).build();
        }
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new IOException("bad URL " + url + ": " + e.getReason());
        }
        HttpRequest req = HttpRequest.newBuilder(uri).GET().timeout(Duration.ofSeconds(60)).build();
        try {
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() >= 400) {
                resp.body().close();
                throw new IOException("HTTP status " + resp.statusCode() + " for " + url);
            }
            return new BufferedInputStream(resp.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while fetching " + url);
        } catch (ConnectException e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            String why = c instanceof UnresolvedAddressException || c instanceof UnknownHostException ? "unknown host"
                    : c.getMessage() != null ? c.getMessage() : c.getClass().getSimpleName();
            throw new IOException("cannot connect for " + url + " (" + why + ")");
        }
    }
}
