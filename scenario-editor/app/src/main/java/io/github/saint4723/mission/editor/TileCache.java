package io.github.saint4723.mission.editor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javafx.application.Platform;
import javafx.scene.image.Image;

/**
 * 배경 지도 타일을 받아 메모리와 디스크(~/.mission-scenario-editor/tiles)에 둔다.
 * 기본은 OpenStreetMap 표준 타일이며, 설정에서 다른 타일 주소({z}/{x}/{y})로 바꿀 수 있다.
 * OSM 타일 이용 정책에 따라 한 번 받은 타일은 디스크에서 다시 쓰고, 동시에 받는 수를 2개로 제한한다.
 */
final class TileCache {
    private static final int MEMORY = 400;
    private final Map<String, Image> memory = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Image> e) {
            return size() > MEMORY;
        }
    });
    private final Set<String> pending = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> failed = Collections.synchronizedSet(new HashSet<>());
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "tiles");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient http = HttpClient.newBuilder()
            .proxy(ProxySelector.getDefault())
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private volatile String urlTemplate;
    private final java.util.List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    TileCache(String urlTemplate) {
        setUrl(urlTemplate);
    }

    void setUrl(String template) {
        this.urlTemplate = template == null || template.isBlank() ? Settings.OSM_TILES : template.strip();
        memory.clear();
        failed.clear();
    }

    /** 타일을 하나 받을 때마다 부른다 (지도 다시 그리기). */
    void addListener(Runnable r) {
        listeners.add(r);
    }

    void removeListener(Runnable r) {
        listeners.remove(r);
    }

    private Path diskPath(int z, int x, int y) {
        String host = Integer.toHexString(urlTemplate.hashCode());
        return Settings.dir().resolve("tiles").resolve(host).resolve(z + "/" + x + "/" + y + ".png");
    }

    /** 있으면 바로 돌려주고, 없으면 받기 시작하고 null을 돌려준다. */
    Image get(int z, int x, int y) {
        String key = z + "/" + x + "/" + y;
        Image img = memory.get(key);
        if (img != null || failed.contains(key) || !pending.add(key)) return img;
        pool.submit(() -> {
            try {
                Path disk = diskPath(z, x, y);
                byte[] bytes;
                if (Files.exists(disk)) {
                    bytes = Files.readAllBytes(disk);
                } else {
                    String url = urlTemplate.replace("{z}", "" + z).replace("{x}", "" + x).replace("{y}", "" + y);
                    HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(15))
                            .header("User-Agent", "MissionScenarioEditor/0.1 (desktop)")
                            .build();
                    HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
                    if (res.statusCode() != 200) throw new IOException("HTTP " + res.statusCode());
                    bytes = res.body();
                    Files.createDirectories(disk.getParent());
                    Files.write(disk, bytes);
                }
                Image loaded = new Image(new ByteArrayInputStream(bytes));
                if (loaded.isError()) throw new IOException("이미지 오류");
                memory.put(key, loaded);
                Platform.runLater(() -> listeners.forEach(Runnable::run));
            } catch (IOException | RuntimeException e) {
                failed.add(key);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                pending.remove(key);
            }
        });
        return null;
    }
}
