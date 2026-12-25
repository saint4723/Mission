package io.github.saint4723.mobilityops;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.mission.CallPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner;
import io.github.saint4723.mobilityops.mission.DeliveryPlanner.Point;
import io.github.saint4723.mobilityops.mission.Mission;
import io.github.saint4723.mobilityops.notify.OperatorWebhook;
import io.github.saint4723.mobilityops.web.TrackController;
import io.github.saint4723.mobilityops.web.TrackController.Track;

/** 고객 화면에 나오는 알림과, 운영자 알림을 메신저 웹훅으로 보내는 것 */
class NoticeTest extends PlatformTest {
    static final BlockingQueue<String> POSTS = new LinkedBlockingQueue<>();
    static volatile int answer = 200;
    static HttpServer messenger;

    @DynamicPropertySource
    static void webhook(DynamicPropertyRegistry r) throws IOException {
        messenger = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        messenger.createContext("/hook", x -> {
            POSTS.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            x.sendResponseHeaders(answer, -1);
            x.close();
        });
        messenger.start();
        r.add("mobility.alert.webhook", () -> "http://127.0.0.1:" + messenger.getAddress().getPort() + "/hook");
        r.add("mobility.alert.gap", () -> "50ms");
    }

    @AfterAll
    static void close() {
        messenger.stop(0);
    }

    @Autowired TrackController tracks;
    @Autowired OperatorWebhook hook;

    @BeforeEach
    void start() throws Exception {
        copyRepo();
        answer = 200;
        platform.reset(TUESDAY.withHour(13));
        while (POSTS.poll(200, TimeUnit.MILLISECONDS) != null) {} // 앞 시험의 알림
    }

    Mission find(String id) {
        return engine.missions().stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
    }

    Mission deliver(boolean noRecipient) {
        return find(platform.order(new DeliveryPlanner.Request("robot-naseong", "base-naseong", null, new Point(600, 400), 1.0, "S", "ambient", "pin", 60, noRecipient)));
    }

    Track track(Mission m) {
        ResponseEntity<Track> r = tracks.track(m.request().token);
        assertEquals(200, r.getStatusCode().value());
        assertEquals("no-store", r.getHeaders().getCacheControl());
        return r.getBody();
    }

    List<String> texts(Mission m) {
        return track(m).messages().stream().map(TrackController.Message::text).collect(java.util.stream.Collectors.toList());
    }

    @Test
    void theCustomerFollowsADelivery() {
        Mission m = deliver(false);
        assertEquals("차량을 기다리는 중", track(m).status());
        assertNull(track(m).eta());
        platform.advance(100);
        assertEquals("배송 중", track(m).status());
        assertNotNull(track(m).vehicleAt());
        Instant eta = track(m).eta();
        while (m.delivery.result == null) platform.advance(5);
        assertTrue(Math.abs(Duration.between(eta, m.delivery.finishedAt).toSeconds()) < 90);
        platform.advance(20); // 문이 닫힌 뒤에 알린다
        List<String> got = texts(m);
        assertEquals(7, got.size(), got.toString());
        assertTrue(got.remove(1).contains("가 배차됨. "));
        assertTrue(got.remove(1).contains("싣는 곳에 도착"));
        assertEquals("배송 1번 접수, 14:00까지 전달", got.get(0));
        assertTrue(got.get(1).endsWith("가 화물을 싣고 출발"));
        assertTrue(got.get(2).contains("곧 도착"));
        assertTrue(got.get(3).endsWith("받는 곳에 도착. 비밀번호로 인증하고 받아 주세요"));
        assertEquals("전달 완료", got.get(4));
        Track t = track(m);
        assertTrue(t.done());
        assertNull(t.vehicleAt()); // 끝난 뒤에는 로봇이 어디로 가는지 보여 주지 않는다
        assertEquals("전달 완료", t.status());
    }

    @Test
    void theCustomerLearnsOfAReturn() {
        Mission m = deliver(true);
        while (!m.state.isFinal()) platform.advance(10);
        assertEquals("수령인이 없어 되가져감", track(m).status());
        assertEquals(1, texts(m).stream().filter(x -> x.contains("수령인이 없어")).count());
        assertEquals(1, texts(m).stream().filter(x -> x.contains("곧 도착")).count());
        assertTrue(texts(m).stream().noneMatch("전달 완료"::equals));
    }

    @Test
    void thePassengerFollowsACall() {
        Mission m = find(platform.call(new CallPlanner.Request("drt-sejong-north", new Point(1500, 900), new Point(400, 700), 2, null)));
        platform.advance(2);
        assertEquals("탑승지로 오는 중", track(m).status());
        while (!m.state.isFinal()) platform.advance(5);
        List<String> got = texts(m);
        assertEquals(5, got.size(), got.toString());
        assertTrue(got.remove(1).contains("가 배차됨. "));
        assertTrue(got.get(0).startsWith("호출 1번 접수, 탑승 예정 13:"));
        assertTrue(got.get(1).contains("곧 도착"));
        assertTrue(got.get(2).contains("탑승지에 도착. 13:"));
        assertTrue(got.get(3).startsWith("하차 완료"));
    }

    @Test
    void cancellingTellsTheCustomerOnce() {
        Mission m = deliver(false);
        platform.advance(1);
        platform.cancel(m.id);
        assertEquals("취소됨", track(m).status());
        List<String> got = texts(m);
        assertTrue(got.remove(1).contains("가 배차됨. "));
        assertEquals(List.of("배송 1번 접수, 14:00까지 전달", "요청이 취소됨"), got);
    }

    @Test
    void onlyTheTokenOpensARequest() {
        Mission a = deliver(false), b = deliver(false);
        assertNotEquals(a.request().token, b.request().token);
        assertTrue(a.request().token.length() >= 24);
        assertEquals(404, tracks.track(a.id).getStatusCode().value());
        assertEquals(404, tracks.track("").getStatusCode().value());
        String token = a.request().token;
        platform.advance(5);
        platform.restartForTest();
        assertEquals("배송 1번", tracks.track(token).getBody().title()); // 서버를 다시 켜도 같은 주소로 본다
    }

    // ---------- 운영자 ----------

    @Test
    void alertsReachTheMessenger() throws Exception {
        deliver(false);
        platform.advance(200); // 화물을 실은 뒤
        platform.fault("DR-01", true);
        platform.advance(700);
        String post = POSTS.poll(5, TimeUnit.SECONDS);
        assertNotNull(post);
        assertTrue(post.startsWith("{\"text\":\"13:"), post);
        assertTrue(post.contains("현장에서 회수해야 함"), post);
        assertFalse(post.contains("접수")); // 고객 알림은 보내지 않는다
        for (int i = 0; i < 50 && hook.problem() != null; i++) Thread.sleep(20); // 답을 받기 전일 수 있다
        assertNull(hook.problem());
    }

    @Test
    void aRefusedPostIsShownAndNotRepeatedForever() throws Exception {
        answer = 404;
        events.add("test", EventLog.Level.ALERT, null, null, null, "시험");
        platform.clock(null, null); // 저장
        assertNotNull(POSTS.poll(5, TimeUnit.SECONDS));
        assertNull(POSTS.poll(1, TimeUnit.SECONDS));
        assertEquals("응답 404", hook.problem());
        answer = 503;
        events.add("test", EventLog.Level.ALERT, null, null, null, "시험");
        platform.clock(null, null);
        for (int i = 0; i < 3; i++) assertNotNull(POSTS.poll(5, TimeUnit.SECONDS), "다시 보내기 " + i);
        assertNull(POSTS.poll(1, TimeUnit.SECONDS));
    }

    @Test
    void manyAlertsBecomeOnePost() throws Exception {
        IntStream.range(0, 30).forEach(i -> events.add("test", EventLog.Level.ALERT, null, null, null, "<!channel> 시험 " + i));
        platform.clock(null, null);
        String post = POSTS.poll(5, TimeUnit.SECONDS);
        assertTrue(post.contains("그 밖에 10건"), post);
        assertTrue(post.contains("&lt;!channel&gt;"), post);
        assertNull(POSTS.poll(500, TimeUnit.MILLISECONDS));
    }
}
