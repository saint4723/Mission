package io.github.saint4723.mobilityops.notify;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.event.EventLog;
import io.github.saint4723.mobilityops.event.EventLog.Event;
import io.github.saint4723.mobilityops.mission.RouteMissionPlanner;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import tools.jackson.databind.json.JsonMapper;

/**
 * 운영자가 확인해야 하는 일을 사내 메신저의 웹훅으로 보낸다. mobility.alert.webhook에 주소를 적었을 때만 켜진다.
 * Slack과 Mattermost가 받는 {"text": "..."} 형식이다. 짧은 시간에 몰린 일은 한 글로 묶는다.
 */
@Component
public class OperatorWebhook {
    private static final Logger log = LoggerFactory.getLogger(OperatorWebhook.class);
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm").withZone(RouteMissionPlanner.KST);
    private static final int TRIES = 3, LINES = 20, WAITING = 1000;

    private final URI url;
    private final Duration gap;
    private final JsonMapper json;
    private final EventLog events;
    private final BlockingQueue<Event> queue = new LinkedBlockingQueue<>(WAITING);
    private volatile String problem;
    private Thread worker;

    public OperatorWebhook(PlatformProperties props, EventLog events, JsonMapper json) {
        String address = props.alert().webhook();
        this.url = address == null || address.isBlank() ? null : URI.create(address.strip());
        if (url != null && !"https".equals(url.getScheme()) && !"http".equals(url.getScheme())) throw new IllegalArgumentException("mobility.alert.webhook은 http(s) 주소여야 합니다");
        this.gap = props.alert().gap();
        this.events = events;
        this.json = json;
    }

    @PostConstruct
    void start() {
        if (url == null) return;
        events.onSaved(list -> list.stream().filter(OperatorWebhook::forOperator).forEach(queue::offer));
        worker = Thread.ofVirtual().name("operator-webhook").start(this::run);
    }

    @PreDestroy
    void stop() {
        if (worker != null) worker.interrupt();
    }

    static boolean forOperator(Event e) {
        return e.level() == EventLog.Level.ALERT || "noticeOperator".equals(e.type());
    }

    public boolean on() {
        return url != null;
    }

    /** 마지막으로 보내지 못한 이유. 잘 가고 있으면 null */
    public String problem() {
        return problem;
    }

    private void run() {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            while (true) {
                List<Event> batch = new ArrayList<>(List.of(queue.take()));
                Thread.sleep(gap); // 잇따라 생기는 일을 모은다
                queue.drainTo(batch);
                send(http, text(batch));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static String text(List<Event> batch) {
        List<String> lines = new ArrayList<>(batch.stream().limit(LINES).map(e -> HM.format(e.at()) + " " + e.message()).toList());
        if (batch.size() > LINES) lines.add("그 밖에 " + (batch.size() - LINES) + "건은 관제 화면에서 확인");
        // 메신저가 명령이나 부르기(@)로 읽는 글자를 막는다
        return String.join("\n", lines).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void send(HttpClient http, String text) throws InterruptedException {
        HttpRequest r = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("text", text)))).build();
        String why = null;
        for (int i = 0; i < TRIES; i++) {
            if (i > 0) Thread.sleep(gap.multipliedBy(2L * i));
            try {
                int code = http.send(r, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (code < 300) {
                    problem = null;
                    return;
                }
                why = "응답 " + code;
                if (code < 500 && code != 429) break; // 주소나 권한이 잘못됨. 다시 보내도 같다
            } catch (java.io.IOException e) {
                why = e.getClass().getSimpleName();
            }
        }
        problem = why;
        log.warn("운영자 알림을 웹훅으로 보내지 못함: {}", why); // 주소에는 비밀 값이 들어 있으므로 적지 않는다
    }
}
