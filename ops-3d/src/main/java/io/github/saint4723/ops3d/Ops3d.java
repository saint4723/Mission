package io.github.saint4723.ops3d;

import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * 3D 관제 화면을 띄우고, 화면이 읽을 운행 상태를 플랫폼 서버에서 받아 넘긴다.
 * 보기 전용이다. 아래에 적은 읽기 주소만 넘기므로 이 앱으로는 운행을 바꿀 수 없다.
 */
public final class Ops3d implements AutoCloseable {
    private static final Set<String> READ = Set.of("/api/session", "/api/snapshot", "/api/map", "/api/trial/snapshot", "/api/trial/map");
    private static final String LIBRARY = "/lib/";
    private static final String LIBRARY_FILES = "/META-INF/resources/webjars/maplibre-gl/6.21.0/dist/";
    private static final Map<String, String> TYPES = Map.of("html", "text/html;charset=UTF-8", "js", "text/javascript;charset=UTF-8", "mjs", "text/javascript;charset=UTF-8",
            "css", "text/css;charset=UTF-8", "json", "application/json;charset=UTF-8");

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final HttpServer server;
    private final URI ops;

    /** port가 0이면 빈 포트를 고른다 */
    Ops3d(int port, URI ops) throws IOException {
        this.ops = ops;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0); // 이 컴퓨터에서만 열린다
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        client.close();
    }

    private void handle(HttpExchange x) throws IOException {
        try (x) {
            String path = x.getRequestURI().getPath(), host = String.valueOf(x.getRequestHeaders().getFirst("Host"));
            x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            x.getResponseHeaders().set("Cache-Control", "no-cache");
            // 다른 웹사이트가 자기 주소를 이 컴퓨터로 돌려 운행 상태를 읽지 못하게 한다
            if (!host.equals("localhost:" + port()) && !host.equals("127.0.0.1:" + port())) send(x, 403, "text", "localhost로 열어 주세요".getBytes(StandardCharsets.UTF_8));
            else if (!"GET".equals(x.getRequestMethod())) send(x, 405, "text", "보기 전용입니다".getBytes(StandardCharsets.UTF_8));
            else if (path.equals("/ops-address")) send(x, 200, "json", ("{\"port\":" + ops.getPort() + "}").getBytes(StandardCharsets.UTF_8));
            else if (READ.contains(path)) forward(x);
            else file(x, path.equals("/") ? "/index.html" : path);
        }
    }

    private void file(HttpExchange x, String path) throws IOException {
        String name = path.startsWith(LIBRARY) ? LIBRARY_FILES + path.substring(LIBRARY.length()) : path.startsWith("/data/") ? path : "/static" + path;
        String type = path.substring(path.lastIndexOf('.') + 1);
        try (InputStream in = path.contains("..") || !TYPES.containsKey(type) ? null : Ops3d.class.getResourceAsStream(name)) {
            if (in == null) {
                send(x, 404, "text", "없는 주소입니다".getBytes(StandardCharsets.UTF_8));
                return;
            }
            x.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self' data: blob:; worker-src 'self' blob:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
            send(x, 200, type, in.readAllBytes());
        }
    }

    /** 브라우저의 로그인(쿠키)을 그대로 넘긴다. 쿠키는 포트를 가리지 않으므로 플랫폼 서버에 로그인한 것이 여기서도 통한다 */
    private void forward(HttpExchange x) throws IOException {
        String query = x.getRequestURI().getRawQuery();
        HttpRequest.Builder q = HttpRequest.newBuilder(ops.resolve(x.getRequestURI().getRawPath() + (query == null ? "" : "?" + query))).timeout(Duration.ofSeconds(20));
        String cookie = x.getRequestHeaders().getFirst("Cookie");
        if (cookie != null) q.header("Cookie", cookie);
        try {
            HttpResponse<byte[]> r = client.send(q.build(), HttpResponse.BodyHandlers.ofByteArray());
            send(x, r.statusCode(), "json", r.body());
        } catch (IOException e) {
            send(x, 502, "json", "{\"error\":\"플랫폼 서버에 연결할 수 없습니다\"}".getBytes(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void send(HttpExchange x, int status, String type, byte[] body) throws IOException {
        x.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(type, "text/plain;charset=UTF-8"));
        x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) x.getResponseBody().write(body);
    }

    private static String option(String[] args, String name, String otherwise) {
        for (String a : args) if (a.startsWith("--" + name + "=")) return a.substring(name.length() + 3);
        return otherwise;
    }

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(option(args, "port", "8090"));
        URI ops = URI.create(option(args, "ops", "http://127.0.0.1:8080"));
        try {
            Ops3d app = new Ops3d(port, ops);
            System.out.println("3D 관제: http://localhost:" + app.port() + "  (플랫폼 서버 " + ops + ")");
        } catch (BindException e) {
            System.err.println(port + " 포트를 이미 쓰고 있습니다. 3D 관제가 이미 켜져 있으면 http://localhost:" + port + " 을 여세요. 다른 포트는 --port=8091 처럼 정합니다.");
            System.exit(1);
        }
    }
}
