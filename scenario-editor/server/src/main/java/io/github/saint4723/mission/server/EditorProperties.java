package io.github.saint4723.mission.server;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * application.yaml의 editor.* 설정.
 *
 * @param repo 임무 정의 저장소 폴더. 비우면 실행 폴더에서 위로 올라가며 spec/schema/가 있는 폴더를 찾는다.
 * @param openBrowser 시작하면 기본 브라우저로 화면을 연다
 * @param anthropicApiKey Claude API 키. 비우면 ANTHROPIC_API_KEY 환경 변수나 `ant auth login` 로그인 정보를 쓴다.
 */
@ConfigurationProperties("editor")
public record EditorProperties(String repo, boolean openBrowser, String anthropicApiKey) {}
