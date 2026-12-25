package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import io.github.saint4723.mobilityops.config.ConfigSnapshot;
import io.github.saint4723.mobilityops.mission.Mission;

/** 고객이 로그인하지 않고 차를 부르고 배송을 맡기고 취소하는 것. 요청 횟수를 세므로 시험마다 다른 곳에서 온 것처럼 보낸다 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CustomerRequestTest extends PlatformTest {
    private static int visitor;
    @Value("${local.server.port}") int port;
    private TestBrowser b;
    private String[] from;

    @BeforeEach
    void visit() throws Exception {
        copyRepo();
        platform.reset(TUESDAY.withHour(13));
        b = new TestBrowser("127.0.0.1", port);
        from = new String[] {"X-Forwarded-For", "203.0.113." + ++visitor, "X-Forwarded-Proto", "https"};
    }

    /** 원점에서 x, y미터 떨어진 곳 */
    static String at(double x, double y) {
        var p = ConfigSnapshot.FRAME.toLatLon(x, y);
        return "{\"lat\":" + p.lat() + ",\"lon\":" + p.lon() + "}";
    }

    HttpResponse<String> ask(String path, String json) {
        if (b.cookie("XSRF-TOKEN").isEmpty()) b.get("/api/request");
        return b.post(path, json, from);
    }

    Mission made(HttpResponse<String> r) {
        assertEquals(200, r.statusCode(), r.body());
        Matcher m = Pattern.compile("\"token\":\"([^\"]+)\"").matcher(r.body());
        assertTrue(m.find(), r.body());
        return engine.missions().stream().filter(x -> x.request() != null && x.request().token.equals(m.group(1))).findFirst().orElseThrow();
    }

    static String call(String from, String to, int people) {
        return "{\"pickup\":" + from + ",\"dropoff\":" + to + ",\"passengers\":" + people + "}";
    }

    static String parcel(String from, String to, double kg) {
        return "{\"pickup\":" + from + ",\"destination\":" + to + ",\"weightKg\":" + kg + ",\"size\":\"S\",\"temperature\":\"ambient\",\"handoverMethod\":\"pin\",\"deadlineMin\":120}";
    }

    @Test
    void aPassengerRidesWithoutLogin() {
        Mission m = made(ask("/api/request/calls", call(at(1500, 900), at(400, 700), 2)));
        assertNotNull(m.call);
        assertEquals("고객", events.after(0).stream().filter(e -> m.id.equals(e.missionId()) && e.type().equals("missionCreated")).findFirst().orElseThrow().actor());
        while (!m.state.isFinal()) platform.advance(10);
        assertEquals(Mission.Result.DELIVERED, m.call.result);
        assertTrue(b.get("/api/track/" + m.request().token).body().contains("운행 완료"));
    }

    /** 탈 곳을 고르면 설 수 있는 승차점을 추천한다. 부른 뒤에는 자기 화면의 열쇠로만 묻는다 */
    @Test
    void recommendsStopPoints() {
        var p = ConfigSnapshot.FRAME.toLatLon(1500, 900);
        String q = "?lat=" + p.lat() + "&lon=" + p.lon();
        var out = b.get("/api/request/points" + q);
        assertEquals(200, out.statusCode(), out.body());
        assertTrue(out.body().contains("walkMin"), out.body());
        var far = ConfigSnapshot.FRAME.toLatLon(9000, 9000);
        assertEquals(400, b.get("/api/request/points?lat=" + far.lat() + "&lon=" + far.lon()).statusCode());
        Mission m = made(ask("/api/request/calls", call(at(1500, 900), at(400, 700), 2)));
        assertEquals(200, b.get("/api/track/" + m.request().token + "/points" + q).statusCode());
        assertEquals(404, b.get("/api/track/none/points" + q).statusCode());
    }

    @Test
    void theParcelGoesToTheServiceThatCanCarryIt() {
        Mission near = made(ask("/api/request/deliveries", parcel(at(300, 300), at(600, 400), 1)));
        assertEquals("robot-naseong", near.serviceId);
        Mission far = made(ask("/api/request/deliveries", parcel(at(300, 300), at(2300, 1500), 1)));
        assertEquals("relay-sejong-demo", far.serviceId);
        for (int i = 0; i < 2000 && !(near.state.isFinal() && far.state.isFinal()); i++) platform.advance(10);
        assertEquals(Mission.Result.DELIVERED, near.delivery.result);
        assertEquals(Mission.Result.DELIVERED, far.delivery.result);
    }

    @Test
    void refusalsSayWhyButNameNoVehicle() throws Exception {
        var out = ask("/api/request/calls", call(at(9000, 9000), at(400, 700), 1));
        assertEquals(400, out.statusCode());
        assertTrue(out.body().contains("구역"), out.body());
        assertTrue(ask("/api/request/calls", call(at(1500, 900), at(400, 700), 9)).body().contains("4명까지"));
        assertTrue(ask("/api/request/calls", "{\"passengers\":1}").body().contains("타는 곳"));
        for (String name : List.of("sejong-fleet", "relay-demo-fleet")) { // 가벼운 것만 싣는 로봇
            Path f = repo.resolve("YAML/fleet/" + name + ".yaml");
            Files.writeString(f, Files.readString(f).replace("maxWeightKg: 20,", "maxWeightKg: 1,"));
        }
        platform.reloadConfig();
        assertEquals(List.of(), platform.configErrors());
        for (String to : List.of(at(600, 400), at(2300, 1500))) {
            var none = ask("/api/request/deliveries", parcel(at(300, 300), to, 5));
            assertEquals(400, none.statusCode(), none.body());
            assertFalse(none.body().matches("(?s).*(DR|PBV)-\\d.*"), none.body());
        }
    }

    @Test
    void theCustomerCancelsUntilTheParcelIsDelivered() {
        Mission m = made(ask("/api/request/deliveries", parcel(at(300, 300), at(600, 400), 1)));
        String track = "/api/track/" + m.request().token;
        assertTrue(b.get(track).body().contains("\"cancellable\":true"));
        assertEquals(403, new TestBrowser("127.0.0.1", port).send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + track + "/cancel")).POST(HttpRequest.BodyPublishers.ofString("{}")), "Content-Type", "application/json").statusCode());
        assertEquals(200, ask(track + "/cancel", "{}").statusCode());
        assertEquals(Mission.State.CANCELLED, m.state);
        assertTrue(happened("customerCancel"));
        assertFalse(happened("operatorCancel"));
        assertEquals(400, ask(track + "/cancel", "{}").statusCode());

        Mission loaded = made(ask("/api/request/deliveries", parcel(at(300, 300), at(600, 400), 1)));
        while (!loaded.delivery.loaded) platform.advance(5);
        String there = "/api/track/" + loaded.request().token;
        assertTrue(b.get(there).body().contains("\"cancellable\":true"));
        assertEquals(200, ask(there + "/cancel", "{}").statusCode());
        assertFalse(loaded.state.isFinal());
        assertTrue(b.get(there).body().contains("\"cancellable\":false"));
        assertEquals(400, ask(there + "/cancel", "{}").statusCode());
        while (!loaded.state.isFinal()) platform.advance(5);
        assertEquals(Mission.State.CANCELLED, loaded.state);
        assertEquals(Mission.Result.RETURNED, loaded.delivery.result);
        assertEquals(404, ask("/api/track/none/cancel", "{}").statusCode());
    }

    @Test
    void theFormShowsWhatIsOpenNow() {
        String day = b.get("/api/request").body();
        assertTrue(day.contains("\"maxPassengers\":4") && day.contains("세종 북부 DRT"), day);
        assertFalse(day.contains("closed"), day);
        platform.reset(TUESDAY);
        assertTrue(b.get("/api/request").body().contains("운영 시간이 아닙니다"));
        for (String path : List.of("/request.html", "/request.js", "/zones.js")) assertEquals(200, b.get(path).statusCode());
    }

    @Test
    void tooManyRequestsWait() {
        for (int i = 0; i < 10; i++) assertEquals(400, ask("/api/request/calls", "{}").statusCode());
        assertEquals(429, ask("/api/request/calls", "{}").statusCode());
        from[1] = "203.0.113.250";
        assertEquals(400, ask("/api/request/calls", "{}").statusCode()); // 다른 곳에서 온 요청은 막지 않는다
    }
}
