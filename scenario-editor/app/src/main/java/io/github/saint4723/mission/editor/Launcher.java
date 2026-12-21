package io.github.saint4723.mission.editor;

import javafx.application.Application;

/**
 * 실행 진입점. JavaFX를 클래스패스에서 실행할 때는 Application을 상속하지 않은 클래스에서 시작해야 한다.
 * 인자: [저장소 폴더] [열 파일…] — 폴더가 없으면 지난번에 연 폴더를 연다.
 */
public final class Launcher {
    private Launcher() {}

    public static void main(String[] args) {
        Application.launch(EditorApp.class, args);
    }
}
