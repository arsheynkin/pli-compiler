package plitest;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.TreeMap;

/** A local HTTP server for tests/http_rest.pli, which starts it through OPTIONS(JAVA). */
public class TestServer {
    private static HttpServer server;

    /** start the server on a free port of 127.0.0.1; returns its base URL */
    public static synchronized String start() throws IOException {
        if (server == null) {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", TestServer::handle);
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "test server");
                t.setDaemon(true);
                return t;
            }));
            // the dispatcher thread is made by start(), and is a daemon only if its maker is:
            // so that the server does not keep the program running
            Thread t = new Thread(server::start);
            t.setDaemon(true);
            t.start();
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void handle(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        int status = 200;
        String reply;
        String type = "text/plain; charset=UTF-8";
        if (path.equals("/echo")) {
            // the method, the query, the headers that start with X- and the content type, and the body
            StringBuilder sb = new StringBuilder(x.getRequestMethod() + " " + x.getRequestURI());
            TreeMap<String, String> h = new TreeMap<>();
            x.getRequestHeaders().forEach((k, v) -> {
                if (k.toLowerCase().startsWith("x-") || k.equalsIgnoreCase("content-type"))
                    h.put(k.toLowerCase(), String.join(",", v));
            });
            h.forEach((k, v) -> sb.append("\n").append(k).append(": ").append(v));
            if (!body.isEmpty()) sb.append("\nbody: ").append(body);
            reply = sb.toString();
            x.getResponseHeaders().add("X-Served-By", "TestServer");
        } else if (path.startsWith("/status/")) {
            status = Integer.parseInt(path.substring(8));
            reply = "{\"error\": " + status + "}";
            type = "application/json";
        } else if (path.equals("/slow")) {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            reply = "late";
        } else if (path.equals("/big")) {
            reply = "0123456789".repeat(4000) + "END";
        } else if (path.equals("/latin1")) {
            reply = "café";
            type = "text/plain; charset=ISO-8859-1";
            byte[] b = reply.getBytes(StandardCharsets.ISO_8859_1);
            x.getResponseHeaders().add("Content-Type", type);
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            x.close();
            return;
        } else if (path.equals("/moved")) {
            x.getResponseHeaders().add("Location", "/echo?from=moved");
            x.sendResponseHeaders(302, -1);
            x.close();
            return;
        } else {
            status = 404;
            reply = "no " + path;
        }
        byte[] b = reply.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", type);
        x.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) x.getResponseBody().write(b);
        x.close();
    }
}
