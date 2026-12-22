package io.github.saint4723.mission.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;

/**
 * spec/schema/의 JSON Schema(2020-12)로 문서를 검증한다. 스키마의 $id(https://github.com/saint4723/Mission/spec/schema/…)는
 * 로컬 파일로 연결하므로 네트워크가 필요 없다.
 */
public final class SchemaValidator {
    static final String ID_PREFIX = "https://github.com/saint4723/Mission/spec/schema/";
    public static final Map<String, String> KIND_TO_SCHEMA = Map.of(
            "MissionTemplate", "mission-template.schema.json",
            "MissionSpec", "mission-spec.schema.json",
            "Route", "route.schema.json",
            "RelayHubSet", "relay-hubs.schema.json",
            "LockerSet", "lockers.schema.json",
            "Fleet", "fleet.schema.json",
            "ServiceConfig", "service-config.schema.json",
            "OddZoneSet", "odd-zones.schema.json",
            "Assignment", "assignment.schema.json",
            "TransferPointSet", "transfer-points.schema.json");

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JsonSchemaFactory factory;
    private final SchemaValidatorsConfig config;
    private final Path dir;
    private final Map<String, JsonSchema> cache = new HashMap<>();

    private SchemaValidator(Path dir) {
        this.dir = dir;
        String local = dir.toUri().toString();
        this.factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012,
                b -> b.schemaMappers(m -> m.mapPrefix(ID_PREFIX, local.endsWith("/") ? local : local + "/")));
        this.config = SchemaValidatorsConfig.builder()
                .formatAssertionsEnabled(true)
                .locale(Locale.KOREAN)
                .build();
    }

    public static SchemaValidator load(Path schemaDir) throws IOException {
        try (Stream<Path> s = Files.list(schemaDir)) {
            if (s.noneMatch(p -> p.toString().endsWith(".schema.json"))) {
                throw new IOException("스키마 파일이 없습니다: " + schemaDir);
            }
        }
        return new SchemaValidator(schemaDir);
    }

    public boolean has(String schemaFile) {
        return Files.exists(dir.resolve(schemaFile));
    }

    private JsonSchema schema(String ref) {
        return cache.computeIfAbsent(ref, r -> factory.getSchema(SchemaLocation.of(ID_PREFIX + r), config));
    }

    /** kind에 맞는 스키마로 문서를 검증한다. */
    public List<Issue> validate(Map<String, Object> doc) {
        Object kind = doc.get("kind");
        String file = kind == null ? null : KIND_TO_SCHEMA.get(kind.toString());
        if (file == null || !has(file)) {
            return List.of(new Issue("kind", "알 수 없는 문서 종류: " + kind));
        }
        return validate(file, doc);
    }

    /** 특정 스키마(파일 이름이나 "common.schema.json#/$defs/location" 같은 참조)로 값을 검증한다. */
    public List<Issue> validate(String ref, Object value) {
        JsonNode node = JSON.valueToTree(value);
        List<Issue> out = new ArrayList<>();
        for (ValidationMessage m : schema(ref).validate(node)) {
            String path = m.getInstanceLocation().toString().replaceFirst("^\\$\\.?", "").replace('.', '/');
            String msg = m.getMessage();
            // 메시지 앞에 붙는 "$.a.b: " 위치 표기는 path로 따로 보여 주므로 뗀다
            int colon = msg.indexOf(": ");
            if (msg.startsWith("$") && colon > 0) msg = msg.substring(colon + 2);
            out.add(new Issue(path, msg));
        }
        out.sort(Comparator.comparing(Issue::path));
        return out;
    }

    public boolean isValid(String ref, Object value) {
        return schema(ref).validate(JSON.valueToTree(value)).isEmpty();
    }
}
