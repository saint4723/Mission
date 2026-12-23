package io.github.saint4723.mission.server;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/** 서버가 도는 컴퓨터에 폴더 선택 창을 띄운다. 로컬 실행(127.0.0.1)에서만 쓰인다. */
final class FolderChooser {
    private FolderChooser() {}

    static boolean available() {
        try {
            if (GraphicsEnvironment.isHeadless()) return false;
            String os = System.getProperty("os.name", "").toLowerCase();
            // 리눅스·유닉스는 화면(DISPLAY)이 있을 때만
            return os.contains("win") || os.contains("mac") || System.getenv("DISPLAY") != null || System.getenv("WAYLAND_DISPLAY") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 고른 폴더의 절대 경로, 취소하면 null */
    static synchronized String choose(Path start) {
        AtomicReference<String> out = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
                } catch (Exception ignored) {
                    // 기본 모양으로 띄운다
                }
                JFileChooser fc = new JFileChooser(start == null ? null : start.toFile());
                fc.setDialogTitle("YAML 파일을 저장할 폴더 (예: C:\\Work\\Mission)");
                fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                fc.setAcceptAllFileFilterUsed(false);
                // 브라우저 뒤에 숨지 않도록 항상 위에 뜨는 빈 창을 부모로 쓴다
                JDialog owner = new JDialog();
                owner.setAlwaysOnTop(true);
                owner.setUndecorated(true);
                owner.setLocationRelativeTo(null);
                owner.setVisible(true);
                try {
                    if (fc.showDialog(owner, "이 폴더 사용") == JFileChooser.APPROVE_OPTION) out.set(fc.getSelectedFile().getAbsolutePath());
                } finally {
                    owner.dispose();
                }
            });
        } catch (Exception | Error e) {
            throw new IllegalArgumentException("폴더 선택 창을 띄우지 못했습니다. 경로를 직접 입력하세요. (" + e.getMessage() + ")");
        }
        return out.get();
    }
}
