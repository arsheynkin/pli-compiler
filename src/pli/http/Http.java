package pli.http;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import pli.runtime.RT;

/**
 * The PL/I HTTP library: the methods that the HTTP_ entries of %INCLUDE PLIHTTP call (OPTIONS(JAVA)).
 *
 * <p>A request returns the response's status code, and keeps the response for HTTP_BODY,
 * HTTP_RESPONSE_HEADER and the others, until the next request on the same thread (task). The
 * headers set by HTTP_HEADER go with the next request only.
 *
 * <p>A request that fails (no connection, a time-out, a bad URL) or gets a status of 400 or more
 * raises CONDITION(HTTPERROR); HTTP_STATUS and HTTP_MSG describe it. If its ON-unit returns, the
 * request returns the status (0 when there was no response). With no ON-unit, it raises ERROR.
 */
public final class Http {
    private Http() {}

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    /** headers that HttpClient sets itself and refuses from a program */
    private static final Set<String> RESTRICTED = Set.of("connection", "content-length", "expect", "host", "upgrade");

    private static final class State {
        final List<String[]> headers = new ArrayList<>();
        Duration timeout = Duration.ofSeconds(60);
        int status;
        String msg = "", body = "";
        Map<String, List<String>> responseHeaders = Map.of();
    }

    private static final ThreadLocal<State> state = ThreadLocal.withInitial(State::new);

    // ------------------------------------------------------------------ before a request

    /** HTTP_HEADER(name, value): a header for the next request */
    public static void header(String name, String value) {
        String n = name.strip();
        if (n.isEmpty() || !n.chars().allMatch(c -> c > ' ' && c < 127 && c != ':'))
            throw misuse("HTTP_HEADER: '" + name + "' is not a header name");
        if (RESTRICTED.contains(n.toLowerCase(Locale.ROOT)))
            throw misuse("HTTP_HEADER: the " + n + " header is set by the library itself");
        state.get().headers.add(new String[] {n, value.strip()});
    }

    /** HTTP_TIMEOUT(seconds): how long a request may take, for this thread's next requests (at first 60) */
    public static void timeout(double seconds) {
        if (!(seconds > 0)) throw misuse("HTTP_TIMEOUT: the time must be more than 0 seconds");
        state.get().timeout = Duration.ofMillis((long) Math.ceil(seconds * 1000));
    }

    // ------------------------------------------------------------------ requests

    /** S = HTTP_GET(url) */
    public static int get(String url) { return send("GET", url, null); }

    /** S = HTTP_DELETE(url) */
    public static int delete(String url) { return send("DELETE", url, null); }

    /** S = HTTP_POST(url, body) */
    public static int post(String url, String body) { return send("POST", url, body); }

    /** S = HTTP_PUT(url, body) */
    public static int put(String url, String body) { return send("PUT", url, body); }

    /** S = HTTP_PATCH(url, body) */
    public static int patch(String url, String body) { return send("PATCH", url, body); }

    /** S = HTTP_REQUEST(method, url) or HTTP_REQUEST(method, url, body): any method */
    public static int request(String method, String url) { return send(method, url, null); }

    public static int request(String method, String url, String body) { return send(method, url, body); }

    private static int send(String method, String url, String body) {
        State s = state.get();
        List<String[]> headers = new ArrayList<>(s.headers);
        s.headers.clear();
        s.status = 0;
        s.msg = "";
        s.body = "";
        s.responseHeaders = Map.of();
        String m = method.strip().toUpperCase(Locale.ROOT);
        if (m.isEmpty() || !m.chars().allMatch(c -> c >= 'A' && c <= 'Z'))
            throw misuse("HTTP_REQUEST: '" + method + "' is not an HTTP method");
        String u = url.strip();
        String what = m + " " + u;
        URI uri;
        try {
            uri = new URI(u);
        } catch (URISyntaxException e) {
            return fail(what, "not a URL: " + e.getReason().toLowerCase(Locale.ROOT)); // the reason: the position it gives differs between JDKs
        }
        if (uri.getScheme() == null || !(uri.getScheme().equalsIgnoreCase("http") || uri.getScheme().equalsIgnoreCase("https"))
                || uri.getHost() == null)
            return fail(what, "not an http:// or https:// URL");
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(s.timeout);
        boolean typed = false;
        for (String[] h : headers) {
            b.header(h[0], h[1]);
            typed |= h[0].equalsIgnoreCase("Content-Type");
        }
        if (body != null && !typed) b.header("Content-Type", looksLikeJson(body) ? "application/json" : "text/plain; charset=UTF-8");
        b.method(m, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<byte[]> r;
        try {
            r = CLIENT.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (HttpTimeoutException e) {
            return fail(what, "no response in " + seconds(s.timeout) + " (HTTP_TIMEOUT sets the time)");
        } catch (IOException e) {
            return fail(what, describe(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return fail(what, "interrupted");
        } catch (IllegalArgumentException e) {
            return fail(what, e.getMessage());
        }
        s.status = r.statusCode();
        s.responseHeaders = r.headers().map();
        s.body = new String(r.body(), charset(r.headers().firstValue("Content-Type").orElse("")));
        if (s.status >= 400) return fail(what, "HTTP " + s.status + reason(s.status));
        return s.status;
    }

    private static boolean looksLikeJson(String body) {
        String t = body.strip();
        return t.startsWith("{") || t.startsWith("[");
    }

    private static Charset charset(String contentType) {
        for (String p : contentType.split(";")) {
            String t = p.strip();
            if (t.regionMatches(true, 0, "charset=", 0, 8)) {
                try {
                    return Charset.forName(t.substring(8).replace("\"", "").strip());
                } catch (RuntimeException e) {
                    break;
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static String seconds(Duration d) {
        long ms = d.toMillis();
        return ms % 1000 == 0 ? ms / 1000 + " seconds" : ms / 1000.0 + " seconds";
    }

    private static String describe(IOException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException) return "cannot connect (no server, or it refused the connection)";
            if (t instanceof java.nio.channels.UnresolvedAddressException || t instanceof java.net.UnknownHostException)
                return "unknown host";
            if (t instanceof javax.net.ssl.SSLException) return "TLS (https) failed: " + t.getMessage();
        }
        Throwable c = e;
        while (c.getCause() != null && (c.getMessage() == null || c.getMessage().isEmpty())) c = c.getCause();
        String m = c.getMessage();
        return m == null || m.isEmpty() ? c.getClass().getSimpleName() : m;
    }

    private static String reason(int status) {
        switch (status) {
            case 400: return " Bad Request";
            case 401: return " Unauthorized";
            case 403: return " Forbidden";
            case 404: return " Not Found";
            case 405: return " Method Not Allowed";
            case 408: return " Request Timeout";
            case 409: return " Conflict";
            case 410: return " Gone";
            case 415: return " Unsupported Media Type";
            case 422: return " Unprocessable Content";
            case 429: return " Too Many Requests";
            case 500: return " Internal Server Error";
            case 501: return " Not Implemented";
            case 502: return " Bad Gateway";
            case 503: return " Service Unavailable";
            case 504: return " Gateway Timeout";
            default: return "";
        }
    }

    /** raise HTTPERROR; the status to return if its ON-unit returns */
    private static int fail(String what, String msg) {
        State s = state.get();
        s.msg = msg + " (" + what + ")";
        if (RT.raiseCondition("HTTPERROR")) return s.status;
        throw RT.signal("ERROR", "HTTP error: " + s.msg + " [no ON CONDITION(HTTPERROR) unit]");
    }

    private static RuntimeException misuse(String msg) {
        return RT.signal("ERROR", "PLIHTTP: " + msg);
    }

    // ------------------------------------------------------------------ the response

    /** HTTP_STATUS(): the status code of the last response (0: there was none) */
    public static int status() { return state.get().status; }

    /** HTTP_MSG(): what went wrong in the last request (the null string: nothing) */
    public static String message() { return state.get().msg; }

    /** HTTP_BODY(): the last response's body (it must fit in 32767 characters) */
    public static String body() {
        String b = state.get().body;
        if (b.length() > 32767)
            throw misuse("HTTP_BODY: the body has " + b.length()
                    + " characters, more than a string holds: use HTTP_BODY(start, length) or HTTP_SAVE");
        return b;
    }

    /** HTTP_BODY(start, length): part of the body, from character start (1 is the first) */
    public static String body(int start, int length) {
        String b = state.get().body;
        if (start < 1 || length < 0) throw misuse("HTTP_BODY: the start must be 1 or more, and the length 0 or more");
        if (length > 32767) throw misuse("HTTP_BODY: a length of more than 32767");
        int from = Math.min(start - 1, b.length());
        return b.substring(from, Math.min(b.length(), from + length));
    }

    /** HTTP_BODY_LENGTH(): the number of characters in the body */
    public static int bodyLength() { return state.get().body.length(); }

    /** HTTP_SAVE(path): write the body to a file, in UTF-8 */
    public static void save(String path) {
        try {
            Files.writeString(Path.of(path.strip()), state.get().body, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            throw misuse("HTTP_SAVE: cannot write " + path.strip() + ": " + e.getMessage());
        }
    }

    /** HTTP_RESPONSE_HEADER(name): a header of the last response (several values joined by ", "), or the null string */
    public static String responseHeader(String name) {
        String n = name.strip();
        for (Map.Entry<String, List<String>> e : state.get().responseHeaders.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(n)) return String.join(", ", e.getValue());
        }
        return "";
    }
}
