package io.github.saint4723.mobilityops.config;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.Issue;
import io.github.saint4723.mission.core.SchemaValidator;
import io.github.saint4723.mission.core.Yaml11;
import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.OddMatch;
import io.github.saint4723.mobilityops.mission.RelayPlanner;
import io.github.saint4723.mobilityops.mission.TemplateExpander;
import io.github.saint4723.mobilityops.road.RoadNetwork;

/**
 * Mission 저장소의 설정 파일을 읽어 검증한다. 서비스 에디터의 저장 폴더인 YAML/&lt;폴더&gt;와 저장소 최상위 &lt;폴더&gt;를 함께 읽고,
 * 같은 id가 두 곳에 있으면 YAML/ 쪽을 쓴다. 오류가 하나라도 있으면 설정을 만들지 않는다.
 */
@Component
public class ConfigLoader {
    /**
     * snapshot은 오류가 있으면 null. files는 읽은 파일의 경로와 내용의 지문으로, 두 결과를 견주면 무엇이 바뀌었는지 알 수 있다.
     * docs는 오류가 있는 파일까지 YAML로 읽힌 모든 설정이다.
     */
    public record Result(ConfigSnapshot snapshot, List<Problem> problems, List<Problem> notices, List<Doc> docs, Map<String, String> files) {
        public List<String> errors() {
            return problems.stream().map(Problem::text).toList();
        }
    }

    /** file: 고칠 파일(저장소 폴더 기준 경로), service: 한 서비스에만 관계있으면 그 id, where: 어디가 잘못되었는지. 모르면 모두 null */
    public record Problem(String file, String service, String where, String message) {
        public String text() {
            return where == null ? message : where + ": " + message;
        }
    }

    public record Doc(String file, String kind, String id, Map<String, Object> content) {}

    private static final Map<String, String> SERVICE_TYPE = Map.of("pbvRoute", "pbv-route", "drt", "drt", "robotDelivery", "robot-delivery", "pbvDelivery", "pbv-delivery", "relayDelivery", "relay-delivery");
    private static final Map<String, String> DEFAULT_TEMPLATE = Map.of("pbv-route", "pbv-fixed-route", "drt", "drt-trip", "robot-delivery", "robot-parcel-delivery", "pbv-delivery", "pbv-parcel-delivery");

    /** 읽는 폴더. 같은 id가 두 곳에 있으면 앞의 것을 쓴다 */
    private static final List<String> FOLDERS = Stream.concat(Stream.of("spec/schema"),
            Stream.of("road-network", "odd", "routes", "fleet", "services", "assignments", "relay-hubs", "lockers", "infra", "templates").flatMap(f -> Stream.of("YAML/" + f, f))).toList();

    /** 정류장이나 거점이 길에서 이보다 멀면 알린다 (m) */
    private static final double OFF_ROAD_M = 50;

    private final Path root;
    private RoadNetwork roads; // 크기 때문에 파일이 바뀔 때만 다시 읽는다
    private String roadsRead;
    private Result last; // 파일이 그대로면 다시 검증하지 않는다

    public ConfigLoader(PlatformProperties props) {
        this.root = locate(props.repo());
    }

    static Path locate(String configured) {
        if (configured != null && !configured.isBlank()) return Path.of(configured).toAbsolutePath().normalize();
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("spec/schema"))) return p;
        }
        throw new IllegalStateException("Mission 저장소 폴더를 찾지 못했습니다. --mobility.repo=<Mission 폴더>로 지정하세요.");
    }

    public Path root() {
        return root;
    }

    public synchronized Result load() {
        Map<String, String> files = new LinkedHashMap<>();
        Map<String, String> texts = new LinkedHashMap<>();
        List<Problem> unread = new ArrayList<>();
        for (String folder : FOLDERS) {
            Path dir = root.resolve(folder);
            if (!Files.isDirectory(dir)) continue;
            List<Path> list;
            try (Stream<Path> s = Files.list(dir)) {
                list = s.filter(p -> p.toString().matches(".*\\.(ya?ml|json)")).sorted().toList();
            } catch (IOException e) {
                unread.add(new Problem(null, null, folder, e.getMessage()));
                continue;
            }
            for (Path p : list) {
                String name = folder + "/" + p.getFileName();
                try {
                    if (folder.endsWith("road-network")) { // 커서 내용 대신 크기와 고친 때를 본다
                        files.put(name, Files.size(p) + " " + Files.getLastModifiedTime(p));
                        continue;
                    }
                    String text = Files.readString(p);
                    files.put(name, fingerprint(text));
                    texts.put(name, text);
                } catch (CharacterCodingException e) {
                    unread.add(new Problem(name, null, name, "UTF-8로 저장한 파일이 아님"));
                } catch (IOException e) {
                    unread.add(new Problem(name, null, name, "파일을 읽지 못함: " + e.getMessage()));
                }
            }
        }
        if (last != null && unread.isEmpty() && last.files().equals(files)) return last;
        Result r = new Reader(texts, unread).run(files);
        last = unread.isEmpty() ? r : null;
        return r;
    }

    private static String fingerprint(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private final class Reader {
        final Map<String, String> texts;
        final List<Problem> errors;
        final List<Problem> notices = new ArrayList<>();
        final List<Doc> read = new ArrayList<>();
        final Map<Object, String> fileOf = new IdentityHashMap<>(); // 읽은 문서가 어느 파일의 것인지
        final Map<String, String> owners = new HashMap<>(); // 종류와 id → 처음 읽은 파일
        final Map<List<String>, Set<String>> repeats = new LinkedHashMap<>(); // [종류, 처음 파일, 겹친 파일] → id
        SchemaValidator schemas;

        Reader(Map<String, String> texts, List<Problem> unread) {
            this.texts = texts;
            this.errors = new ArrayList<>(unread);
        }

        void error(Map<String, Object> doc, String where, String message) {
            errors.add(new Problem(fileOf.get(doc), serviceId(doc), where, message));
        }

        void notice(Map<String, Object> doc, String message) {
            notices.add(new Problem(doc == null ? null : fileOf.get(doc), serviceId(doc), null, message));
        }

        static String serviceId(Map<String, Object> doc) {
            return doc != null && "ServiceConfig".equals(doc.get("kind")) ? Docs.str(doc, "metadata", "id") : null;
        }

        Result run(Map<String, String> files) {
            ConfigSnapshot s = snapshot();
            return new Result(errors.isEmpty() ? s : null, List.copyOf(errors), List.copyOf(notices), List.copyOf(read), files);
        }

        /** 오류가 있으면 null */
        ConfigSnapshot snapshot() {
            try {
                schemas = SchemaValidator.load(root.resolve("spec/schema"));
            } catch (IOException e) {
                errors.add(new Problem(null, null, null, "스키마를 읽지 못함: " + e.getMessage()));
                return null;
            }
            var odd = docs("odd", "OddZoneSet", "id");
            var routes = docs("routes", "Route", "id");
            var fleets = docs("fleet", "Fleet", "id");
            var services = docs("services", "ServiceConfig", "id");
            var assignments = docs("assignments", "Assignment", "id");
            var hubSets = docs("relay-hubs", "RelayHubSet", "id");
            var lockerSets = docs("lockers", "LockerSet", "id");
            var infraSets = docs("infra", "InfraSet", "id");
            var templates = docs("templates", "MissionTemplate", "name");
            if (!errors.isEmpty()) return null;

            Map<String, Map<String, Object>> zones = new LinkedHashMap<>();
            Map<String, Map<String, Object>> sites = new LinkedHashMap<>();
            Map<String, Agent> agents = new LinkedHashMap<>();
            Map<String, Map<String, Object>> hubs = new LinkedHashMap<>();
            Map<String, Map<String, Object>> lockers = new LinkedHashMap<>();
            Map<String, Map<String, Object>> infra = new LinkedHashMap<>();
            infraSets.values().forEach(d -> Docs.maps(d, "units").forEach(u -> put(d, infra, u, "이동형 인프라")));
            lockerSets.values().forEach(d -> Docs.maps(d, "lockers").forEach(l -> put(d, lockers, l, "무인보관함")));
            hubSets.values().forEach(d -> Docs.maps(d, "hubs").forEach(h -> {
                put(d, hubs, h, "중계거점");
                ConfigSnapshot.strings(h.get("lockers")).stream().filter(l -> !lockers.containsKey(l)).forEach(l -> error(d, "중계거점 " + h.get("id"), "없는 무인보관함 '" + l + "'"));
            }));
            odd.values().forEach(d -> Docs.maps(d, "zones").forEach(z -> put(d, zones, z, "ODD 구역")));
            fleets.values().forEach(d -> Docs.maps(d, "sites").forEach(s -> put(d, sites, s, "거점")));
            fleets.values().forEach(d -> Docs.maps(d, "agents").forEach(a -> agent(d, a, sites, zones, agents)));
            reportRepeats();

            routes.forEach((id, r) -> zone(r, zones, Docs.str(r, "odd"), "노선 " + id));
            services.forEach((id, s) -> {
                if ("relay-delivery".equals(s.get("serviceType"))) relayService(id, s, services, routes, zones, hubs, templates);
                else service(id, s, routes, zones, sites, templates);
                ConfigSnapshot.strings(Docs.get(s, "robotDelivery", "lockers")).stream().filter(l -> !lockers.containsKey(l)).forEach(l -> error(s, "서비스 " + id, "없는 무인보관함 '" + l + "'"));
            });
            assignments.forEach((id, a) -> assignment(id, a, services, agents));
            services.forEach((id, s) -> unassigned(id, s, assignments));
            RoadNetwork network = roads();
            if (network != null) offRoad(network, routes, sites, hubs);
            if (!errors.isEmpty()) return null;
            return new ConfigSnapshot(root, Instant.now(), routes, zones, sites, agents, services, assignments, templates, hubs, lockers, infra, network, notices.stream().map(Problem::text).toList());
        }

        /** YAML/road-network/나 road-network/ 폴더의 길망. 둘 다 있으면 YAML/ 쪽을 쓰고, 없으면 null */
        RoadNetwork roads() {
            try {
                List<Path> files = List.of();
                for (String folder : List.of("YAML/road-network", "road-network")) {
                    Path dir = root.resolve(folder);
                    if (!files.isEmpty() || !Files.isDirectory(dir)) continue;
                    try (Stream<Path> s = Files.list(dir)) {
                        files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
                    }
                }
                if (files.isEmpty()) {
                    notice(null, "길망 파일(YAML/road-network/*.json 또는 road-network/*.json)이 없어 이동 시간을 직선 거리로 어림합니다");
                    return null;
                }
                Path f = files.getFirst();
                if (files.size() > 1) notice(null, "길망 파일이 여러 개라 " + f.getFileName() + "만 씁니다");
                String version = f + " " + Files.size(f) + " " + Files.getLastModifiedTime(f);
                if (!version.equals(roadsRead)) {
                    roads = RoadNetwork.load(f, ConfigSnapshot.FRAME);
                    roadsRead = version;
                }
                return roads;
            } catch (IOException | RuntimeException e) {
                error(null, "road-network", "길망을 읽지 못함: " + e.getMessage());
                return null;
            }
        }

        /** 길에서 멀리 떨어진 곳은 이동 시간이 어긋나므로 알린다 */
        void offRoad(RoadNetwork network, Map<String, Map<String, Object>> routes, Map<String, Map<String, Object>> sites, Map<String, Map<String, Object>> hubs) {
            List<String> far = new ArrayList<>();
            routes.values().forEach(r -> Stream.concat(Docs.maps(r, "stops").stream(), Docs.maps(r, "returnStops").stream()).forEach(s -> off(network, RoadNetwork.Mode.CAR, "정류장", s, far)));
            sites.values().forEach(s -> off(network, "robotBase".equals(s.get("kind")) ? RoadNetwork.Mode.WALK : RoadNetwork.Mode.CAR, "거점", s, far));
            hubs.values().forEach(h -> {
                off(network, RoadNetwork.Mode.CAR, "중계거점(차도)", h, far);
                off(network, RoadNetwork.Mode.WALK, "중계거점(보도)", h, far);
            });
            if (!far.isEmpty()) notice(null, "길에서 " + (int) OFF_ROAD_M + "m 넘게 떨어져 이동 시간이 실제와 다를 수 있는 곳: " + String.join(", ", new LinkedHashSet<>(far)));
        }

        void off(RoadNetwork network, RoadNetwork.Mode mode, String what, Map<String, Object> at, List<String> far) {
            double d = network.offRoad(mode, Docs.num(Docs.get(at, "location", "x")), Docs.num(Docs.get(at, "location", "y")));
            if (d > OFF_ROAD_M) far.add(what + " " + at.get("name") + (Double.isInfinite(d) ? "(300m 안에 길이 없어 직선으로 계산)" : "(" + Math.round(d) + "m)"));
        }

        Map<String, Map<String, Object>> docs(String folder, String kind, String idKey) {
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            for (String dir : List.of("YAML/" + folder + "/", folder + "/")) {
                for (Map.Entry<String, String> file : texts.entrySet()) {
                    String name = file.getKey();
                    if (!name.startsWith(dir) || name.endsWith(".json")) continue;
                    Map<String, Object> doc;
                    try {
                        doc = Yaml11.loadMap(file.getValue());
                    } catch (RuntimeException e) {
                        errors.add(new Problem(name, null, name, "YAML 오류: " + e.getMessage()));
                        continue;
                    }
                    if (doc == null || !kind.equals(doc.get("kind"))) {
                        errors.add(new Problem(name, null, name, "kind가 " + kind + "이어야 함"));
                        continue;
                    }
                    fileOf.put(doc, name);
                    String id = Docs.str(doc, "metadata", idKey);
                    List<Issue> issues = schemas.validate(doc);
                    issues.forEach(i -> error(doc, name, i.path() + " " + i.message()));
                    if (issues.isEmpty() && out.putIfAbsent(id, doc) != null) {
                        notice(doc, name + ": 같은 id '" + id + "'가 먼저 읽은 파일에 있어 쓰지 않음");
                        continue;
                    }
                    read.add(new Doc(name, kind, id, doc));
                }
            }
            return out;
        }

        void put(Map<String, Object> doc, Map<String, Map<String, Object>> map, Map<String, Object> v, String what) {
            String id = Docs.str(v, "id");
            if (!repeated(doc, what, id)) map.put(id, v);
        }

        /** 이미 읽은 id인지. 같은 두 파일에서 겹친 것은 오류 하나로 모은다 */
        boolean repeated(Map<String, Object> doc, String what, String id) {
            String first = owners.putIfAbsent(what + " " + id, fileOf.get(doc));
            if (first == null) return false;
            repeats.computeIfAbsent(List.of(what, first, fileOf.get(doc)), k -> new LinkedHashSet<>()).add(id);
            return true;
        }

        void reportRepeats() {
            repeats.forEach((k, ids) -> {
                String first = k.get(1), file = k.get(2);
                errors.add(new Problem(file, null, null, k.get(0) + " id 중복: " + String.join(", ", ids) + (first.equals(file) ? " (" + file + " 안에 두 번 있음)" : " (" + first + "와 " + file + "에 모두 있음)")));
            });
        }

        void zone(Map<String, Object> doc, Map<String, ?> zones, String id, String where) {
            if (id != null && !zones.containsKey(id)) error(doc, where, "odd/에 없는 ODD 구역 '" + id + "'");
        }

        void agent(Map<String, Object> doc, Map<String, Object> a, Map<String, Map<String, Object>> sites, Map<String, Map<String, Object>> zones, Map<String, Agent> out) {
            String id = Docs.str(a, "id");
            if (repeated(doc, "차량", id)) return;
            Map<String, Object> home = sites.get(Docs.str(a, "home"));
            if (home == null) {
                error(doc, "차량 " + id, "거점(home)이 없거나 등록되지 않음");
                return;
            }
            double cap = a.get("passengerCapacity") instanceof Number n ? n.doubleValue() : 0;
            Agent v = new Agent(id, Docs.str(a, "type"), Docs.str(a, "name"), new LinkedHashSet<>(ConfigSnapshot.strings(a.get("capabilities"))),
                    (int) cap, Docs.str(a, "home"), Docs.num(Docs.get(home, "location", "x")), Docs.num(Docs.get(home, "location", "y")),
                    ConfigSnapshot.odd(Docs.map(a, "odd")), cargo(Docs.map(a, "cargo")));
            out.put(id, v);
            if (v.odd() != null) v.odd().zones().forEach(z -> zone(doc, zones, z, "차량 " + id));
        }

        Agent.Cargo cargo(Map<String, Object> c) {
            if (c.isEmpty()) return null;
            return new Agent.Cargo(Docs.num(c.get("maxWeightKg")), ConfigSnapshot.strings(c.get("sizes")),
                    c.containsKey("temperatures") ? ConfigSnapshot.strings(c.get("temperatures")) : List.of("ambient"), c.get("compartments") instanceof Number n ? n.intValue() : 1);
        }

        void service(String id, Map<String, Object> s, Map<String, Map<String, Object>> routes, Map<String, Map<String, Object>> zones,
                     Map<String, Map<String, Object>> sites, Map<String, Map<String, Object>> templates) {
            String where = "서비스 " + id;
            hours(s, where);
            ConfigSnapshot.strings(Docs.get(s, "odd", "zones")).forEach(z -> zone(s, zones, z, where));
            String tplName = templateOf(s);
            Map<String, Object> tpl = templates.get(tplName);
            if (tpl == null) error(s, where, "없는 템플릿 '" + tplName + "'");
            else TemplateExpander.unsupported(tpl).forEach(u -> error(tpl, "템플릿 " + tplName, u));
            if ("drt".equals(s.get("serviceType")) || "pbv-delivery".equals(s.get("serviceType"))) return;
            if ("robot-delivery".equals(s.get("serviceType"))) {
                ConfigSnapshot.strings(Docs.get(s, "robotDelivery", "hubs")).stream().filter(h -> !sites.containsKey(h)).forEach(h -> error(s, where, "없는 거점 '" + h + "'"));
                Agent.Odd odd = ConfigSnapshot.odd(Docs.map(s, "odd"));
                for (String h : ConfigSnapshot.strings(Docs.get(s, "robotDelivery", "hubs"))) {
                    Map<String, Object> hub = sites.get(h);
                    if (hub == null || odd == null) continue;
                    double x = Docs.num(Docs.get(hub, "location", "x")), y = Docs.num(Docs.get(hub, "location", "y"));
                    if (odd.zones().stream().map(zones::get).noneMatch(z -> z != null && Area.contains(Docs.maps(z, "area"), x, y))) {
                        notice(s, "'" + Docs.str(s, "metadata", "title") + "'의 거점 '" + Docs.str(hub, "name") + "'이(가) 서비스 ODD 구역 밖에 있습니다");
                    }
                }
                return;
            }
            Map<String, Object> route = routes.get(Docs.str(s, "pbvRoute", "route"));
            if (route == null) error(s, where, "없는 노선 '" + Docs.str(s, "pbvRoute", "route") + "'");
            else if (s.containsKey("odd") && !ConfigSnapshot.strings(Docs.get(s, "odd", "zones")).contains(Docs.str(route, "odd"))) {
                error(s, where, "노선의 ODD 구역 '" + Docs.str(route, "odd") + "'이 서비스 ODD에 없음");
            }
            String depot = Docs.str(s, "pbvRoute", "depot");
            if (depot != null && !sites.containsKey(depot)) error(s, where, "없는 차고지 '" + depot + "'");
        }

        void relayService(String id, Map<String, Object> s, Map<String, Map<String, Object>> services, Map<String, Map<String, Object>> routes, Map<String, Map<String, Object>> zones,
                          Map<String, Map<String, Object>> hubs, Map<String, Map<String, Object>> templates) {
            String where = "서비스 " + id;
            hours(s, where);
            ConfigSnapshot.strings(Docs.get(s, "odd", "zones")).forEach(z -> zone(s, zones, z, where));
            ConfigSnapshot.strings(Docs.get(s, "relayDelivery", "relayHubs")).stream().filter(h -> !hubs.containsKey(h)).forEach(h -> error(s, where, "없는 중계거점 '" + h + "'"));
            Set<String> stops = new HashSet<>();
            ConfigSnapshot.strings(Docs.get(s, "relayDelivery", "relayHubs")).stream().map(hubs::get).filter(h -> h != null && h.containsKey("stop")).forEach(h -> stops.add(Docs.str(h, "stop")));
            for (String t : ConfigSnapshot.strings(Docs.get(s, "relayDelivery", "trunkRoutes"))) {
                Map<String, Object> trunk = services.get(t);
                Map<String, Object> route = trunk == null ? null : routes.get(Docs.str(trunk, "pbvRoute", "route"));
                if (trunk == null || !"pbv-route".equals(trunk.get("serviceType"))) error(s, where, "간선으로 쓸 노선 서비스가 없음 '" + t + "'");
                else if (route != null && RelayPlanner.stopsOf(route).stream().filter(stops::contains).count() < 2) error(s, where, "'" + t + "'의 노선이 서비스의 중계거점 두 곳에 서지 않음 (중계거점의 정류장을 확인)");
            }
            Object listed = Docs.get(s, "relayDelivery", "transferMethods");
            List<String> methods = RelayPlanner.methods(listed);
            if (methods.isEmpty()) error(s, where, "쓸 수 있는 환적 방식이 없음. 직접 환적은 더 쓰지 않으므로 다른 방식을 고를 것");
            else if (ConfigSnapshot.strings(listed).contains("direct")) notice(s, where + ": 직접 환적은 더 쓰지 않아 나머지 방식으로만 나릅니다");
            for (String m : methods) {
                List<Map<String, Object>> found = templates.values().stream().filter(t -> m.equals(Docs.str(t, "metadata", "transferMethod"))).toList();
                if (found.isEmpty()) error(s, where, "환적 방식 " + m + "의 템플릿이 없음");
                else TemplateExpander.unsupported(found.getFirst()).forEach(u -> error(found.getFirst(), "템플릿 " + Docs.str(found.getFirst(), "metadata", "name"), u));
            }
        }

        void hours(Map<String, Object> s, String where) {
            for (Map<String, Object> h : Docs.maps(s, "hours")) {
                if (ConfigSnapshot.minutes(h.get("from")) >= ConfigSnapshot.minutes(h.get("to"))) error(s, where, "운영 시작이 끝보다 늦거나 같음");
            }
        }

        void assignment(String id, Map<String, Object> a, Map<String, Map<String, Object>> services, Map<String, Agent> agents) {
            for (Map<String, Object> e : Docs.maps(a, "entries")) {
                String ref = Docs.str(e, "service", "ref");
                Map<String, Object> svc = services.get(ref);
                String where = "배정표 " + id;
                if (svc == null || !SERVICE_TYPE.get(Docs.str(e, "service", "kind")).equals(svc.get("serviceType"))) {
                    wrong(a, ref, where, "없는 서비스이거나 종류가 다름 '" + ref + "'");
                    continue;
                }
                for (String aid : ConfigSnapshot.strings(e.get("agents"))) {
                    Agent v = agents.get(aid);
                    if (v == null) wrong(a, ref, where, "등록되지 않은 차량 '" + aid + "'");
                    else OddMatch.gaps(v, needed(svc, v)).forEach(g -> wrong(a, ref, where, aid + " ODD 불일치: " + g));
                }
            }
        }

        void wrong(Map<String, Object> assignment, String service, String where, String message) {
            errors.add(new Problem(fileOf.get(assignment), service, where, message));
        }

        /** 차량이 갖춰야 할 ODD. 연계 배송은 도로와 보도를 나눠 맡으므로 서비스 구역 가운데 다닐 수 있는 곳만 따진다 */
        Agent.Odd needed(Map<String, Object> svc, Agent v) {
            Agent.Odd odd = ConfigSnapshot.odd(Docs.map(svc, "odd"));
            if (odd == null || v.odd() == null || !"relay-delivery".equals(svc.get("serviceType"))) return odd;
            List<String> shared = odd.zones().stream().filter(z -> v.odd().zones().contains(z)).toList();
            return shared.isEmpty() ? odd : new Agent.Odd(shared, odd.timeOfDay(), odd.weather(), odd.maxSpeedKph());
        }

        void unassigned(String id, Map<String, Object> s, Map<String, Map<String, Object>> assignments) {
            String title = Docs.str(s, "metadata", "title");
            boolean used = assignments.values().stream().flatMap(a -> Docs.maps(a, "entries").stream()).anyMatch(e -> id.equals(Docs.str(e, "service", "ref")));
            if (!used) notice(s, "'" + title + "'에 배정된 차량이 없어 운행하지 않습니다");
        }
    }

    public static String templateOf(Map<String, Object> service) {
        String t = switch (String.valueOf(service.get("serviceType"))) {
            case "robot-delivery" -> Docs.str(service, "robotDelivery", "template");
            case "pbv-delivery" -> Docs.str(service, "pbvDelivery", "template");
            case "drt" -> Docs.str(service, "drt", "template");
            default -> Docs.str(service, "pbvRoute", "template");
        };
        return t != null ? t : DEFAULT_TEMPLATE.get(service.get("serviceType"));
    }
}
