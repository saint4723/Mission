package io.github.saint4723.ops3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

class Ops3dTest {
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final HttpClient client = HttpClient.newHttpClient();
    private HttpServer ops;
    private Ops3d app;

    @BeforeEach
    void open() throws IOException {
        ops = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ops.createContext("/", x -> {
            asked.add(x.getRequestMethod() + " " + x.getRequestURI() + " " + x.getRequestHeaders().getFirst("Cookie"));
            byte[] body = "{\"error\":\"로그인이 필요합니다\"}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(401, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        ops.start();
        app = new Ops3d(0, URI.create("http://127.0.0.1:" + ops.getAddress().getPort()));
    }

    @AfterEach
    void close() {
        app.close();
        ops.stop(0);
        client.close();
    }

    private HttpRequest.Builder to(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path));
    }

    private HttpResponse<String> send(HttpRequest.Builder q) throws Exception {
        return client.send(q.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void 화면과_지도_자료를_준다() throws Exception {
        for (String path : List.of("/", "/app.js", "/lib/maplibre-gl.mjs", "/lib/maplibre-gl-worker.mjs", "/lib/maplibre-gl.css", "/data/city/sejong.json", "/data/roads/sejong.json"))
            assertEquals(200, send(to(path)).statusCode(), path);
        assertTrue(send(to("/app.js")).headers().firstValue("Content-Type").orElse("").startsWith("text/javascript"));
        for (String path : List.of("/none.js", "/../Ops3d.class", "/lib/../../x.js")) assertEquals(404, send(to(path)).statusCode(), path);
    }

    @Test
    void 읽기만_로그인과_함께_넘긴다() throws Exception {
        assertEquals(401, send(to("/api/trial/snapshot?after=3").header("Cookie", "JSESSIONID=a")).statusCode());
        assertEquals(List.of("GET /api/trial/snapshot?after=3 JSESSIONID=a"), asked);
        assertEquals(405, send(to("/api/snapshot").POST(HttpRequest.BodyPublishers.ofString("{}"))).statusCode());
        assertEquals(404, send(to("/api/accounts")).statusCode());
        assertEquals(1, asked.size());
    }

    @Test
    void 플랫폼_서버가_꺼져_있으면_알린다() throws Exception {
        ops.stop(0);
        assertEquals(502, send(to("/api/snapshot")).statusCode());
    }

    @Test
    void 다른_이름으로_들어오면_막는다() throws Exception {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), app.port())) {
            s.getOutputStream().write("GET /api/snapshot HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            assertTrue(new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8).startsWith("HTTP/1.1 403"));
        }
        assertTrue(asked.isEmpty());
    }
}
