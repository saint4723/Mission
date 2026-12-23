package io.github.saint4723.mobilityops.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import io.github.saint4723.mission.core.Docs;
import io.github.saint4723.mission.core.Issue;
import io.github.saint4723.mission.core.SchemaValidator;
import io.github.saint4723.mission.core.Yaml11;
import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.fleet.Agent;
import io.github.saint4723.mobilityops.fleet.OddMatch;
import io.github.saint4723.mobilityops.mission.TemplateExpander;

/**
 * Mission 저장소의 설정 파일을 읽어 검증한다. 서비스 에디터의 저장 폴더인 YAML/&lt;폴더&gt;와 저장소 최상위 &lt;폴더&gt;를 함께 읽고,
 * 같은 id가 두 곳에 있으면 YAML/ 쪽을 쓴다. 오류가 하나라도 있으면 설정을 만들지 않는다.
 */
@Component
public class ConfigLoader {
    /** snapshot은 오류가 있으면 null */
    public record Result(ConfigSnapshot snapshot, List<String> errors) {}

    private static final Map<String, String> SERVICE_TYPE = Map.of("pbvRoute", "pbv-route", "drt", "drt", "robotDelivery", "robot-delivery");
    public static final String PBV_TEMPLATE = "pbv-fixed-route";
    public static final String ROBOT_TEMPLATE = "robot-parcel-delivery";

    private final Path root;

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

    public Result load() {
        return new Reader().run();
    }

    private final class Reader {
        final List<String> errors = new ArrayList<>();
        final List<String> notices = new ArrayList<>();
        SchemaValidator schemas;

        Result run() {
            try {
                schemas = SchemaValidator.load(root.resolve("spec/schema"));
            } catch (IOException e) {
                return new Result(null, List.of("스키마를 읽지 못함: " + e.getMessage()));
            }
            var odd = docs("odd", "OddZoneSet", "id");
            var routes = docs("routes", "Route", "id");
            var fleets = docs("fleet", "Fleet", "id");
            var services = docs("services", "ServiceConfig", "id");
            var assignments = docs("assignments", "Assignment", "id");
            var templates = docs("templates", "MissionTemplate", "name");
            if (!errors.isEmpty()) return new Result(null, errors);

            Map<String, Map<String, Object>> zones = new LinkedHashMap<>();
            Map<String, Map<String, Object>> sites = new LinkedHashMap<>();
            Map<String, Agent> agents = new LinkedHashMap<>();
            odd.values().forEach(d -> Docs.maps(d, "zones").forEach(z -> put(zones, Docs.str(z, "id"), z, "ODD 구역")));
            fleets.values().forEach(d -> Docs.maps(d, "sites").forEach(s -> put(sites, Docs.str(s, "id"), s, "거점")));
            fleets.values().forEach(d -> Docs.maps(d, "agents").forEach(a -> agent(a, sites, agents)));

            routes.forEach((id, r) -> zone(zones, Docs.str(r, "odd"), "노선 " + id));
            agents.values().forEach(a -> {
                if (a.odd() != null) a.odd().zones().forEach(z -> zone(zones, z, "차량 " + a.id()));
            });
            services.forEach((id, s) -> service(id, s, routes, zones, sites, templates));
            assignments.forEach((id, a) -> assignment(id, a, services, agents));
            services.forEach((id, s) -> notice(id, s, assignments));
            if (!errors.isEmpty()) return new Result(null, errors);
            return new Result(new ConfigSnapshot(root, Instant.now(), routes, zones, sites, agents, services, assignments, templates, notices), List.of());
        }

        Map<String, Map<String, Object>> docs(String folder, String kind, String idKey) {
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            for (Path dir : List.of(root.resolve("YAML").resolve(folder), root.resolve(folder))) {
                if (!Files.isDirectory(dir)) continue;
                List<Path> files;
                try (Stream<Path> s = Files.list(dir)) {
                    files = s.filter(p -> p.toString().matches(".*\\.ya?ml")).sorted().toList();
                } catch (IOException e) {
                    errors.add(dir + ": " + e.getMessage());
                    continue;
                }
                for (Path p : files) {
                    String name = root.relativize(p).toString().replace('\\', '/');
                    Map<String, Object> doc;
                    try {
                        doc = Yaml11.loadMap(Files.readString(p));
                    } catch (IOException | RuntimeException e) {
                        errors.add(name + ": YAML 오류: " + e.getMessage());
                        continue;
                    }
                    if (doc == null || !kind.equals(doc.get("kind"))) {
                        errors.add(name + ": kind가 " + kind + "이어야 함");
                        continue;
                    }
                    List<Issue> issues = schemas.validate(doc);
                    issues.forEach(i -> errors.add(name + ": " + i.path() + " " + i.message()));
                    if (!issues.isEmpty()) continue;
                    String id = Docs.str(doc, "metadata", idKey);
                    if (out.putIfAbsent(id, doc) != null) notices.add(name + ": 같은 id '" + id + "'가 먼저 읽은 파일에 있어 쓰지 않음");
                }
            }
            return out;
        }

        void put(Map<String, Map<String, Object>> map, String id, Map<String, Object> v, String what) {
            if (map.putIfAbsent(id, v) != null) errors.add(what + " id 중복: " + id);
        }

        void zone(Map<String, ?> zones, String id, String where) {
            if (id != null && !zones.containsKey(id)) errors.add(where + ": odd/에 없는 ODD 구역 '" + id + "'");
        }

        void agent(Map<String, Object> a, Map<String, Map<String, Object>> sites, Map<String, Agent> out) {
            String id = Docs.str(a, "id");
            Map<String, Object> home = sites.get(Docs.str(a, "home"));
            if (home == null) {
                errors.add("차량 " + id + ": 거점(home)이 없거나 등록되지 않음");
                return;
            }
            double cap = a.get("passengerCapacity") instanceof Number n ? n.doubleValue() : 0;
            Agent v = new Agent(id, Docs.str(a, "type"), Docs.str(a, "name"), new LinkedHashSet<>(ConfigSnapshot.strings(a.get("capabilities"))),
                    (int) cap, Docs.str(a, "home"), Docs.num(Docs.get(home, "location", "x")), Docs.num(Docs.get(home, "location", "y")),
                    ConfigSnapshot.odd(Docs.map(a, "odd")), cargo(Docs.map(a, "cargo")));
            if (out.putIfAbsent(id, v) != null) errors.add("차량 id 중복: " + id);
        }

        Agent.Cargo cargo(Map<String, Object> c) {
            if (c.isEmpty()) return null;
            return new Agent.Cargo(Docs.num(c.get("maxWeightKg")), ConfigSnapshot.strings(c.get("sizes")),
                    c.containsKey("temperatures") ? ConfigSnapshot.strings(c.get("temperatures")) : List.of("ambient"));
        }

        void service(String id, Map<String, Object> s, Map<String, Map<String, Object>> routes, Map<String, Map<String, Object>> zones,
                     Map<String, Map<String, Object>> sites, Map<String, Map<String, Object>> templates) {
            String where = "서비스 " + id;
            for (Map<String, Object> h : Docs.maps(s, "hours")) {
                if (ConfigSnapshot.minutes(h.get("from")) >= ConfigSnapshot.minutes(h.get("to"))) errors.add(where + ": 운영 시작이 끝보다 늦거나 같음");
            }
            ConfigSnapshot.strings(Docs.get(s, "odd", "zones")).forEach(z -> zone(zones, z, where));
            if ("drt".equals(s.get("serviceType"))) return;
            String tplName = templateOf(s);
            Map<String, Object> tpl = templates.get(tplName);
            if (tpl == null) errors.add(where + ": 없는 템플릿 '" + tplName + "'");
            else TemplateExpander.unsupported(tpl).forEach(u -> errors.add("템플릿 " + tplName + ": " + u));
            if ("robot-delivery".equals(s.get("serviceType"))) {
                ConfigSnapshot.strings(Docs.get(s, "robotDelivery", "hubs")).stream().filter(h -> !sites.containsKey(h)).forEach(h -> errors.add(where + ": 없는 거점 '" + h + "'"));
                Agent.Odd odd = ConfigSnapshot.odd(Docs.map(s, "odd"));
                for (String h : ConfigSnapshot.strings(Docs.get(s, "robotDelivery", "hubs"))) {
                    Map<String, Object> hub = sites.get(h);
                    if (hub == null || odd == null) continue;
                    double x = Docs.num(Docs.get(hub, "location", "x")), y = Docs.num(Docs.get(hub, "location", "y"));
                    if (odd.zones().stream().map(zones::get).noneMatch(z -> z != null && Area.contains(Docs.maps(z, "area"), x, y))) {
                        notices.add("'" + Docs.str(s, "metadata", "title") + "'의 거점 '" + Docs.str(hub, "name") + "'이(가) 서비스 ODD 구역 밖에 있습니다");
                    }
                }
                return;
            }
            Map<String, Object> route = routes.get(Docs.str(s, "pbvRoute", "route"));
            if (route == null) errors.add(where + ": 없는 노선 '" + Docs.str(s, "pbvRoute", "route") + "'");
            else if (s.containsKey("odd") && !ConfigSnapshot.strings(Docs.get(s, "odd", "zones")).contains(Docs.str(route, "odd"))) {
                errors.add(where + ": 노선의 ODD 구역 '" + Docs.str(route, "odd") + "'이 서비스 ODD에 없음");
            }
            String depot = Docs.str(s, "pbvRoute", "depot");
            if (depot != null && !sites.containsKey(depot)) errors.add(where + ": 없는 차고지 '" + depot + "'");
        }

        void assignment(String id, Map<String, Object> a, Map<String, Map<String, Object>> services, Map<String, Agent> agents) {
            for (Map<String, Object> e : Docs.maps(a, "entries")) {
                String ref = Docs.str(e, "service", "ref");
                Map<String, Object> svc = services.get(ref);
                String where = "배정표 " + id;
                if (svc == null || !SERVICE_TYPE.get(Docs.str(e, "service", "kind")).equals(svc.get("serviceType"))) {
                    errors.add(where + ": 없는 서비스이거나 종류가 다름 '" + ref + "'");
                    continue;
                }
                for (String aid : ConfigSnapshot.strings(e.get("agents"))) {
                    Agent v = agents.get(aid);
                    if (v == null) errors.add(where + ": 등록되지 않은 차량 '" + aid + "'");
                    else OddMatch.gaps(v, ConfigSnapshot.odd(Docs.map(svc, "odd"))).forEach(g -> errors.add(where + ": " + aid + " ODD 불일치: " + g));
                }
            }
        }

        void notice(String id, Map<String, Object> s, Map<String, Map<String, Object>> assignments) {
            String title = Docs.str(s, "metadata", "title");
            if ("drt".equals(s.get("serviceType"))) {
                notices.add("'" + title + "'은 아직 운행하지 않습니다 (지금은 PBV 노선과 배송로봇 서비스만 지원)");
                return;
            }
            boolean used = assignments.values().stream().flatMap(a -> Docs.maps(a, "entries").stream()).anyMatch(e -> id.equals(Docs.str(e, "service", "ref")));
            if (!used) notices.add("'" + title + "'에 배정된 차량이 없어 운행하지 않습니다");
        }
    }

    public static String templateOf(Map<String, Object> service) {
        boolean robot = "robot-delivery".equals(service.get("serviceType"));
        String t = Docs.str(service, robot ? "robotDelivery" : "pbvRoute", "template");
        return t != null ? t : robot ? ROBOT_TEMPLATE : PBV_TEMPLATE;
    }
}
