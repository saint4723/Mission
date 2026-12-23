package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.net.CookieManager;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import io.github.saint4723.mobilityops.account.AccountTestAccess;
import io.github.saint4723.mobilityops.account.Accounts;
import io.github.saint4723.mobilityops.account.Accounts.Role;

/** 실제로 포트를 열고 브라우저처럼 요청해서 로그인과 권한을 확인한다 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=0.0.0.0")
class LoginTest extends PlatformTest {
    static final String PW = "correct-horse-7";
    @Autowired Accounts accounts;
    @Autowired org.springframework.context.ApplicationContext context;
    @Value("${local.server.port}") int port;

    /** 쿠키를 기억하는 브라우저 하나 */
    class Browser {
        final CookieManager jar = new CookieManager();
        final HttpClient http = HttpClient.newBuilder().cookieHandler(jar).build();
        final String host;

        Browser(String host) {
            this.host = host;
        }

        String cookie(String name) {
            return jar.getCookieStore().getCookies().stream().filter(c -> c.getName().equals(name)).map(c -> c.getValue()).findFirst().orElse("");
        }

        HttpResponse<String> get(String path, String... headers) {
            return send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + path)).GET(), headers);
        }

        HttpResponse<String> post(String path, String json) {
            if (cookie("XSRF-TOKEN").isEmpty()) get("/api/session");
            return send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + path)).POST(HttpRequest.BodyPublishers.ofString(json)), "Content-Type", "application/json", "X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
        }

        HttpResponse<String> login(String name, String pw) {
            get("/api/session");
            String form = "username=" + URLEncoder.encode(name, StandardCharsets.UTF_8) + "&password=" + URLEncoder.encode(pw, StandardCharsets.UTF_8);
            var r = send(HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + "/api/login")).POST(HttpRequest.BodyPublishers.ofString(form)), "Content-Type", "application/x-www-form-urlencoded", "X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
            get("/api/session");
            return r;
        }

        private HttpResponse<String> send(HttpRequest.Builder b, String... headers) {
            if (headers.length > 0) b.headers(headers);
            try {
                return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }
    }

    Browser as(String name) {
        Browser b = new Browser("127.0.0.1");
        assertEquals(204, b.login(name, PW).statusCode());
        return b;
    }

    @BeforeEach
    void people() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        db.update("delete from account");
        AccountTestAccess.reopen(accounts);
        accounts.create("boss", PW, Role.ADMIN);
        accounts.create("oper", PW, Role.OPERATOR);
        accounts.create("view", PW, Role.VIEWER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/snapshot", "/api/scenarios", "/api/map", "/api/accounts", "/app.js", "/", "/index.html"})
    void nothingIsShownWithoutLogin(String path) {
        var r = new Browser("127.0.0.1").get(path);
        assertEquals(path.startsWith("/api/") ? 401 : 302, r.statusCode());
        if (r.statusCode() == 302) assertTrue(r.headers().firstValue("Location").orElseThrow().endsWith("/login.html"));
    }

    @Test
    void changesNeedLoginAndTheToken() {
        Browser b = new Browser("127.0.0.1");
        assertEquals(401, b.post("/api/clock", "{\"paused\":true}").statusCode());
        Browser boss = as("boss");
        assertEquals(200, boss.post("/api/clock", "{\"paused\":true}").statusCode());
        assertTrue(platform.paused());
        boss.jar.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN")).forEach(c -> c.setValue("forged"));
        // 다른 사이트가 이 사람의 브라우저로 보내는 요청은 열쇠를 모른다
        var r = boss.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/clock")).POST(HttpRequest.BodyPublishers.ofString("{\"paused\":false}")), "Content-Type", "application/json");
        assertEquals(403, r.statusCode());
        assertTrue(platform.paused());
        platform.clock(null, false);
    }

    @Test
    void eachRoleDoesOnlyItsPart() {
        String order = "{\"serviceId\":\"robot-naseong\"}";
        Browser view = as("view"), oper = as("oper"), boss = as("boss");
        for (Browser b : List.of(view, oper, boss)) assertEquals(200, b.get("/api/snapshot").statusCode());
        assertEquals(403, view.post("/api/deliveries/random", order).statusCode());
        assertEquals(200, oper.post("/api/deliveries/random", order).statusCode());
        assertEquals(403, view.post("/api/vehicles/DR-01/fault", "{}").statusCode());
        for (String path : List.of("/api/clock", "/api/sim/reset", "/api/config/reload", "/api/config/editor", "/api/accounts", "/api/accounts/view", "/api/accounts/view/delete")) assertEquals(403, oper.post(path, "{}").statusCode(), path);
        assertEquals(403, oper.get("/api/accounts").statusCode());
        assertEquals(200, boss.get("/api/accounts").statusCode());
        assertFalse(boss.get("/api/accounts").body().contains("$2"), "비밀번호를 내보내지 않는다");
        assertEquals("oper", events.after(0).stream().filter(e -> e.type().equals("missionCreated") && e.actor() != null).findFirst().orElseThrow().actor());
        platform.advance(1);
        assertTrue(events.after(0).stream().filter(e -> e.type().equals("taskAssigned")).allMatch(e -> e.actor() == null));
    }

    @Test
    void changedAccountsTakeEffectAtOnce() {
        Browser oper = as("oper"), view = as("view"), other = as("oper");
        accounts.role("view", Role.OPERATOR);
        assertEquals(200, view.post("/api/deliveries/random", "{\"serviceId\":\"robot-naseong\"}").statusCode());
        assertEquals(400, oper.post("/api/password", "{\"current\":\"wrong\",\"next\":\"another-pass-9\"}").statusCode());
        assertEquals(200, oper.post("/api/password", "{\"current\":\"" + PW + "\",\"next\":\"another-pass-9\"}").statusCode());
        assertEquals(401, other.get("/api/snapshot").statusCode()); // 다른 곳에 남은 로그인도 끊긴다
        assertEquals(401, new Browser("127.0.0.1").login("oper", PW).statusCode());
        assertEquals(204, new Browser("127.0.0.1").login("oper", "another-pass-9").statusCode());
        accounts.delete("view");
        assertEquals(401, view.get("/api/snapshot").statusCode());
        assertThrows(IllegalArgumentException.class, () -> accounts.delete("boss"));
        assertThrows(IllegalArgumentException.class, () -> accounts.role("boss", Role.VIEWER));
    }

    @Test
    void springMakesNoAccountOfItsOwn() {
        assertEquals(0, context.getBeanNamesForType(org.springframework.security.core.userdetails.UserDetailsService.class).length);
    }

    @Test
    void logoutEndsTheSession() {
        Browser b = as("oper");
        String session = b.cookie("JSESSIONID");
        assertEquals(204, b.post("/api/logout", "{}").statusCode());
        assertEquals(401, new Browser("127.0.0.1").get("/api/snapshot", "Cookie", "JSESSIONID=" + session).statusCode());
    }

    @Test
    void guessingIsSlowedDown() {
        accounts.create("target", PW, Role.VIEWER);
        Browser b = new Browser("127.0.0.1");
        for (int i = 0; i < 5; i++) assertTrue(b.login("target", "wrong-" + i).body().contains("맞지 않습니다"));
        var r = b.login("target", PW);
        assertEquals(401, r.statusCode());
        assertTrue(r.body().contains("1분 뒤에"), r.body());
        assertEquals(b.login("nobody", "x").body(), b.login("oper", "x").body()); // 있는 아이디인지 알려 주지 않는다
    }

    @Test
    void theFirstAdminNeedsTheCodeFromTheServerLog() {
        assertEquals(400, new Browser("127.0.0.1").post("/api/setup", "{\"code\":\"X\",\"username\":\"evil\",\"password\":\"" + PW + "\"}").statusCode());
        db.update("delete from account");
        AccountTestAccess.reopen(accounts);
        Browser b = new Browser("127.0.0.1");
        assertTrue(b.get("/api/session").body().contains("\"setup\":true"));
        String code = AccountTestAccess.setupCode(accounts);
        for (int i = 0; i < 10; i++) assertEquals(400, b.post("/api/setup", "{\"code\":\"WRONG\",\"username\":\"evil\",\"password\":\"" + PW + "\"}").statusCode());
        assertNotEquals(code, AccountTestAccess.setupCode(accounts)); // 여러 번 틀리면 코드가 바뀐다
        code = AccountTestAccess.setupCode(accounts);
        assertEquals(400, b.post("/api/setup", "{\"code\":\"" + code + "\",\"username\":\"first\",\"password\":\"short\"}").statusCode());
        assertEquals(200, b.post("/api/setup", "{\"code\":\"" + code.toLowerCase() + "\",\"username\":\"first\",\"password\":\"" + PW + "\"}").statusCode());
        assertEquals(204, b.login("first", PW).statusCode());
        assertEquals(400, b.post("/api/setup", "{\"code\":\"" + code + "\",\"username\":\"second\",\"password\":\"" + PW + "\"}").statusCode());
        AccountTestAccess.reopen(accounts); // 서버를 다시 켜도 남아 있다
        assertEquals(Role.ADMIN, accounts.find("first").role());
    }

    @Test
    void theCustomerPageNeedsNoLogin() {
        String id = platform.randomOrder("robot-naseong");
        String token = engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow().request().token;
        Browser b = new Browser("127.0.0.1");
        for (String path : List.of("/track.html", "/track.js", "/style.css", "/login.html", "/login.js", "/webjars/leaflet/1.9.4/dist/leaflet.js", "/api/track/" + token)) assertEquals(200, b.get(path).statusCode(), path);
        assertEquals(404, b.get("/api/track/" + id).statusCode());
        assertTrue(b.get("/track.html").headers().firstValue("Content-Security-Policy").orElseThrow().contains("default-src 'self'"));
    }

    /** 다른 컴퓨터처럼 이 컴퓨터의 바깥 주소로 들어온다 */
    @Test
    void otherComputersNeedHttps() throws Exception {
        String address = NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses).filter(a -> a instanceof java.net.Inet4Address && !a.isLoopbackAddress()).map(InetAddress::getHostAddress).findFirst().orElse(null);
        org.junit.jupiter.api.Assumptions.assumeTrue(address != null, "바깥 주소가 없는 컴퓨터");
        Browser far = new Browser(address);
        for (String path : List.of("/login.html", "/api/session", "/track.html", "/")) assertEquals(403, far.get(path).statusCode(), path);
        // 같은 컴퓨터의 https 프록시를 거쳐 온 요청. 쿠키는 https에서만 보내게 표시한다
        var r = new Browser("127.0.0.1").get("/api/session", "X-Forwarded-Proto", "https", "X-Forwarded-For", "203.0.113.9");
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("XSRF-TOKEN")).allMatch(c -> c.contains("Secure")), r.headers().toString());
        assertEquals(403, new Browser("127.0.0.1").get("/api/session", "X-Forwarded-Proto", "http", "X-Forwarded-For", "203.0.113.9").statusCode());
    }
}
