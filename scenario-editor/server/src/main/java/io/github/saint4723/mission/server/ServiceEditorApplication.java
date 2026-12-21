package io.github.saint4723.mission.server;

import java.awt.Desktop;
import java.net.URI;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;

/**
 * PBV·DRT·배송로봇 서비스 에디터 로컬 서버. 웹 화면(static/)을 띄우고, 저장소 폴더 읽기·저장과
 * PBV 노선형 서술 생성(Claude API)을 REST로 제공한다. 같은 화면이 GitHub Pages에서는 서버 없이 돈다.
 */
@SpringBootApplication
@EnableConfigurationProperties(EditorProperties.class)
public class ServiceEditorApplication {
    private static final Logger log = LoggerFactory.getLogger(ServiceEditorApplication.class);

    private final EditorProperties props;
    private final Environment env;
    private final MissionRepoHolder repo;

    public ServiceEditorApplication(EditorProperties props, Environment env, MissionRepoHolder repo) {
        this.props = props;
        this.env = env;
        this.repo = repo;
    }

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(ServiceEditorApplication.class);
        app.setHeadless(false); // 기본 브라우저를 열기 위해
        app.run(args);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void ready() {
        String url = "http://localhost:" + env.getProperty("local.server.port", "8765") + "/";
        log.info("서비스 에디터: {} (저장소 {})", url, repo.root());
        if (!props.openBrowser()) return;
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception e) {
            log.info("브라우저를 열지 못했습니다. 주소창에 {} 를 넣으세요.", url);
        }
    }
}
