package io.github.saint4723.mobilityops;

import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

/** 쿠키를 기억하는 브라우저 하나 */
class TestBrowser {
    final CookieManager jar = new CookieManager();
    final HttpClient http = HttpClient.newBuilder().cookieHandler(jar).build();
    final String host;
    final int port;

    TestBrowser(String host, int port) {
        this.host = host;
        this.port = port;
    }

    String cookie(String name) {
        return jar.getCookieStore().getCookies().stream().filter(c -> c.getName().equals(name)).map(c -> c.getValue()).findFirst().orElse("");
    }

    HttpResponse<String> get(String path, String... headers) {
        return send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + path)).GET(), headers);
    }

    HttpResponse<String> post(String path, String json, String... more) {
        if (cookie("XSRF-TOKEN").isEmpty()) get("/api/session");
        return send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + path)).POST(HttpRequest.BodyPublishers.ofString(json)),
                Stream.concat(Stream.of("Content-Type", "application/json", "X-XSRF-TOKEN", cookie("XSRF-TOKEN")), Stream.of(more)).toArray(String[]::new));
    }

    HttpResponse<String> login(String name, String pw) {
        get("/api/session");
        String form = "username=" + URLEncoder.encode(name, StandardCharsets.UTF_8) + "&password=" + URLEncoder.encode(pw, StandardCharsets.UTF_8);
        var r = send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + "/api/login")).POST(HttpRequest.BodyPublishers.ofString(form)), "Content-Type", "application/x-www-form-urlencoded", "X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
        get("/api/session");
        return r;
    }

    HttpResponse<String> send(HttpRequest.Builder b, String... headers) {
        if (headers.length > 0) b.headers(headers);
        try {
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
