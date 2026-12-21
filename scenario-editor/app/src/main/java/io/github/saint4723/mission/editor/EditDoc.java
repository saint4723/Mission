package io.github.saint4723.mission.editor;

import java.nio.file.Path;
import java.util.Map;

import io.github.saint4723.mission.core.DocKind;
import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.Yaml11;

/** 에디터에서 열린 문서 하나. path가 null이면 아직 저장하지 않은 새 문서. */
final class EditDoc {
    Path path;
    final Map<String, Object> root;
    String header;
    boolean dirty;

    EditDoc(Path path, Map<String, Object> root, String header) {
        this.path = path;
        this.root = root;
        this.header = header == null ? "" : header;
    }

    DocKind kind() {
        return DocKind.of(root);
    }

    String id() {
        String id = kind() == DocKind.TEMPLATE ? Docs.str(root, "metadata", "name") : Docs.str(root, "metadata", "id");
        return id == null || id.isBlank() ? "(id 없음)" : id;
    }

    String title() {
        String name = path != null ? path.getFileName().toString() : id() + " (새 파일)";
        return (dirty ? "● " : "") + name;
    }

    String yaml() {
        return Yaml11.dump(root, header);
    }
}
