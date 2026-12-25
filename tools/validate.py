#!/usr/bin/env python3
"""임무 정의 파일 검증 도구.

1) JSON Schema 검증 (spec/schema/)
2) 스키마로 표현하기 어려운 의미 검증
   - 템플릿: 태스크 id 중복, after/sync/sameAgentAs 참조, 선후 순환, ${inputs.*} 참조, 예외 규칙 target
   - 명세: 템플릿(이름+버전) 존재, 필수 파라미터 누락, 정의되지 않은 파라미터,
           파라미터 타입과 범위, routeRef·relayHubRef·lockerRef가 실제로 있는지, 반복 횟수 >= 복제 수,
           중계 템플릿의 환적 방식(입력의 transferMethod, 없으면 metadata.transferMethod)을 고른 중계거점이 지원하는지,
           무인보관함 경유일 때 고른 보관함이 그 중계거점에 연결되어 있는지,
           service로 엔진에 맡긴 주문은 후보 템플릿이 있고 그 가운데 하나 이상이 params로 수행 가능한지
   - 노선: 정류장 id 중복
   - 중계거점: id 중복, 연결된 무인보관함(lockers/)과 정류장(routes/)이 있는지, 시간대의 시작이 끝보다 빠른지
   - 무인보관함: id 중복

사용법:
  python tools/validate.py                      # routes/, lockers/, relay-hubs/, templates/, examples/, odd/, fleet/, services/, assignments/ 전체
                                                # (YAML/ 아래의 같은 이름 폴더도 함께 읽는다)
  python tools/validate.py FILE...              # 지정 파일
  python tools/validate.py --expect-fail DIR    # DIR의 파일이 모두 실패해야 통과
"""
import argparse
import json
import re
import sys
from pathlib import Path

import yaml
from jsonschema import Draft202012Validator, FormatChecker
from referencing import Registry, Resource

import service_rules

ROOT = Path(__file__).resolve().parent.parent
SCHEMA_DIR = ROOT / "spec" / "schema"
KIND_TO_SCHEMA = {
    "MissionTemplate": "mission-template.schema.json",
    "MissionSpec": "mission-spec.schema.json",
    "Route": "route.schema.json",
    "RelayHubSet": "relay-hubs.schema.json",
    "LockerSet": "lockers.schema.json",
    "InfraSet": "infra.schema.json",
    "Fleet": "fleet.schema.json",
    "ServiceConfig": "service-config.schema.json",
    "Assignment": "assignment.schema.json",
    "OddZoneSet": "odd-zones.schema.json",
}
NOTIFY_TARGETS = {"affected", "operator", "passengers", "customer"}
INPUT_REF = re.compile(r"\$\{inputs\.([a-zA-Z0-9]+)")


SERVICES = {}    # ODD 구역·노선·차량 등록·서비스 설정 참조 (odd/, routes/, fleet/, services/): service_rules.load_registry


def load_schemas():
    registry = Registry()
    schemas = {}
    for p in SCHEMA_DIR.glob("*.schema.json"):
        s = json.loads(p.read_text(encoding="utf-8"))
        registry = registry.with_resource(s["$id"], Resource.from_contents(s))
        schemas[p.name] = s
    return schemas, registry


def load_templates():
    out = {}
    for p in sorted((ROOT / "templates").glob("*.y*ml")):
        doc = yaml.safe_load(p.read_text(encoding="utf-8"))
        if isinstance(doc, dict) and doc.get("kind") == "MissionTemplate":
            m = doc.get("metadata", {})
            out[(m.get("name"), str(m.get("version")))] = doc
    return out


def load_routes():
    out = {}
    for p in service_rules.data_files(ROOT, "routes"):
        doc = yaml.safe_load(p.read_text(encoding="utf-8"))
        if isinstance(doc, dict) and doc.get("kind") == "Route":
            out[doc.get("metadata", {}).get("id")] = doc
    return out


def _load_registry(folder, kind, key):
    out = {}
    for p in sorted((ROOT / folder).glob("*.y*ml")):
        doc = yaml.safe_load(p.read_text(encoding="utf-8"))
        if isinstance(doc, dict) and doc.get("kind") == kind:
            for item in doc.get(key) or []:
                if isinstance(item, dict) and item.get("id"):
                    out[item["id"]] = item
    return out


RELAY_HUBS = {}   # 중계거점 id → 항목 (relay-hubs/)
LOCKERS = {}      # 무인보관함 id → 항목 (lockers/)
TRANSFER_METHODS = {"staffManual", "lockerVia", "robotBoarding", "direct"}


def walk_strings(node):
    if isinstance(node, str):
        yield node
    elif isinstance(node, dict):
        for v in node.values():
            yield from walk_strings(v)
    elif isinstance(node, list):
        for v in node:
            yield from walk_strings(v)


def check_template(doc):
    errs = []
    tasks = doc.get("tasks", [])
    ids = [t["id"] for t in tasks]
    dup = {i for i in ids if ids.count(i) > 1}
    if dup:
        errs.append(f"태스크 id 중복: {sorted(dup)}")
    idset = set(ids)
    for t in tasks:
        for a in t.get("after", []):
            if a not in idset:
                errs.append(f"{t['id']}.after: 없는 태스크 '{a}'")
            if a == t["id"]:
                errs.append(f"{t['id']}.after: 자기 자신을 참조")
        for w in t.get("sync", {}).get("with", []):
            if w not in idset:
                errs.append(f"{t['id']}.sync.with: 없는 태스크 '{w}'")
        same = t.get("assign", {}).get("sameAgentAs")
        if same and same not in idset:
            errs.append(f"{t['id']}.assign.sameAgentAs: 없는 태스크 '{same}'")
    # 선후 순환 검사
    graph = {t["id"]: [a for a in t.get("after", []) if a in idset] for t in tasks}
    state = {}

    def visit(n, path):
        if state.get(n) == 1:
            errs.append("선후 관계 순환: " + " -> ".join(path + [n]))
            return
        if state.get(n) == 2:
            return
        state[n] = 1
        for m in graph.get(n, []):
            visit(m, path + [n])
        state[n] = 2

    for n in graph:
        visit(n, [])
    # ${inputs.X} 참조
    declared = set((doc.get("inputs") or {}).keys())
    for s in walk_strings([doc.get("tasks", []), doc.get("replicas", {}), doc.get("exceptions", {})]):
        for name in INPUT_REF.findall(s):
            if name not in declared:
                errs.append(f"정의되지 않은 입력 참조: ${{inputs.{name}}}")
    # 중계 템플릿은 중계거점을 고르는 입력이 있어야 함
    if (doc.get("metadata") or {}).get("transferMethod"):
        if not any((v or {}).get("type") == "relayHubRef" for v in (doc.get("inputs") or {}).values()):
            errs.append("metadata.transferMethod가 있는 중계 템플릿에 relayHubRef 입력이 없음")
    for name, spec in (doc.get("inputs") or {}).items():
        if (spec or {}).get("transferMethod") and spec.get("type") != "relayHubRef":
            errs.append(f"inputs.{name}.transferMethod: relayHubRef 입력에만 쓸 수 있음")
    # 예외 규칙 target
    for ev, steps in (doc.get("exceptions") or {}).items():
        for st in steps:
            tg = st.get("target")
            if tg and tg not in idset and tg not in NOTIFY_TARGETS:
                errs.append(f"exceptions.{ev}: 알 수 없는 target '{tg}'")
    return errs


def _dup(ids, what):
    dup = sorted({i for i in ids if ids.count(i) > 1})
    return [f"{what} id 중복: {dup}"] if dup else []


def _check_hours(item, field):
    """HH:MM-HH:MM의 시작이 끝보다 늦으면 그 시간대는 한 번도 열리지 않는다"""
    out = []
    for r in item.get(field) or []:
        start, end = r.split("-")
        if start >= end:
            out.append(f"{item['id']}.{field}: 시작이 끝보다 늦거나 같음 '{r}' (자정을 넘기면 두 줄로 나누어 적음)")
    return out


def check_lockers(doc):
    lockers = doc["lockers"]
    return _dup([lk["id"] for lk in lockers], "무인보관함") + [e for lk in lockers for e in _check_hours(lk, "operatingHours")]


def check_relay_hubs(doc, routes=None):
    hubs = doc.get("hubs", [])
    errs = _dup([h["id"] for h in hubs], "중계거점")
    stops = {s.get("id") for r in (routes or {}).values() for s in (r.get("stops") or []) + (r.get("returnStops") or [])}
    for h in hubs:
        for lk in h.get("lockers", []):
            if lk not in LOCKERS:
                errs.append(f"{h['id']}.lockers: lockers/에 없는 무인보관함 '{lk}'")
        errs += _check_hours(h, "staffHours") + _check_hours(h, "operatingHours")
        if h.get("stop") and h["stop"] not in stops:
            errs.append(f"{h['id']}.stop: routes/에 없는 정류장 '{h['stop']}'")
    return errs


def check_route(doc):
    ids = [s["id"] for s in doc.get("stops", [])]
    dup = sorted({i for i in ids if ids.count(i) > 1})
    return [f"정류장 id 중복: {dup}"] if dup else []


def _type_ok(kind, v, routes, validator_for_location):
    if kind == "integer":
        return isinstance(v, int) and not isinstance(v, bool)
    if kind == "number":
        return isinstance(v, (int, float)) and not isinstance(v, bool)
    if kind == "boolean":
        return isinstance(v, bool)
    if kind in ("string", "zoneRef", "duration"):
        return isinstance(v, str)
    if kind == "datetime":
        return isinstance(v, str) and FormatChecker().conforms(v, "date-time")
    if kind == "routeRef":
        return isinstance(v, str) and v in routes
    if kind == "relayHubRef":
        return isinstance(v, str) and v in RELAY_HUBS
    if kind == "lockerRef":
        return isinstance(v, str) and v in LOCKERS
    if kind == "transferMethod":
        return isinstance(v, str) and v in TRANSFER_METHODS
    if kind == "location":
        return validator_for_location["location"].is_valid(v)
    if kind == "parcel":
        return validator_for_location["parcel"].is_valid(v)
    return True


def _input_ref(expr):
    m = re.fullmatch(r"\$\{inputs\.([a-zA-Z0-9]+)\}", expr) if isinstance(expr, str) else None
    return m.group(1) if m else None


def check_spec(doc, templates, routes=None, location_validator=None):
    if "service" in doc:
        return check_service_spec(doc, templates, routes, location_validator)
    t = doc.get("template", {})
    key = (t.get("name"), str(t.get("version")))
    tpl = templates.get(key)
    if tpl is None:
        return [f"템플릿을 찾을 수 없음: {key[0]}@{key[1]} (templates/ 확인)"]
    return check_params(tpl, doc.get("params") or {}, routes or {}, location_validator)


def latest_templates(templates):
    """이름마다 가장 높은 버전의 템플릿."""
    best = {}
    for (name, ver), tpl in templates.items():
        try:
            v = tuple(int(x) for x in ver.split("."))
        except ValueError:
            continue
        if name not in best or v > best[name][0]:
            best[name] = (v, tpl)
    return {name: tpl for name, (_, tpl) in sorted(best.items())}


def service_candidates(service, templates):
    types = service.get("types") or []
    methods = service.get("transferMethods")
    out = {}
    for name, tpl in latest_templates(templates).items():
        m = tpl.get("metadata") or {}
        if m.get("serviceType") not in types:
            continue
        if methods and m.get("serviceType") == "transfer-delivery" and m.get("transferMethod") not in methods:
            continue
        out[name] = tpl
    return out


def check_service_spec(doc, templates, routes=None, location_validator=None):
    service = doc["service"]
    params = doc.get("params") or {}
    if service.get("transferMethods") and "transfer-delivery" not in service.get("types", []):
        return ["service.transferMethods는 types에 transfer-delivery가 있을 때만 쓸 수 있음"]
    cands = service_candidates(service, templates)
    if not cands:
        return [f"service 조건에 맞는 템플릿이 없음 (types={service.get('types')}, transferMethods={service.get('transferMethods')})"]
    known = {k for tpl in cands.values() for k in (tpl.get("inputs") or {})}
    errs = [f"어느 후보 템플릿에도 없는 파라미터: {k}" for k in params if k not in known]
    results = {}
    for name, tpl in cands.items():
        inputs = tpl.get("inputs") or {}
        sub = {k: v for k, v in params.items() if k in inputs}   # 다른 후보의 입력은 이 템플릿에서 무시
        results[name] = check_params(tpl, sub, routes or {}, location_validator)
    if not any(not e for e in results.values()):
        errs.append("이 params로 수행할 수 있는 후보 템플릿이 없음")
        for name, e in results.items():
            errs.extend(f"  {name}: {x}" for x in e)
    return errs


def check_params(tpl, params, routes, location_validator):
    errs = []
    inputs = tpl.get("inputs") or {}
    for name, spec in inputs.items():
        if spec.get("required", True) and "default" not in spec and name not in params:
            errs.append(f"필수 파라미터 누락: {name}")
    for name, v in params.items():
        if name not in inputs:
            errs.append(f"템플릿에 없는 파라미터: {name}")
            continue
        spec = inputs[name]
        if not _type_ok(spec["type"], v, routes, location_validator):
            what = {"routeRef": "routes/에 없는 노선",
                    "relayHubRef": "relay-hubs/에 없는 중계거점",
                    "lockerRef": "lockers/에 없는 무인보관함",
                    "transferMethod": "환적 방식(staffManual, lockerVia, robotBoarding, direct)이 아님"}.get(spec["type"], f"{spec['type']} 타입이 아님")
            errs.append(f"{name}: {what} ({v!r})")
            continue
        if "enum" in spec and v not in spec["enum"]:
            errs.append(f"{name}: {v!r}는 허용 값 {spec['enum']}에 없음")
        if isinstance(v, (int, float)) and not isinstance(v, bool):
            if "minimum" in spec and v < spec["minimum"]:
                errs.append(f"{name}: {v} < 최솟값 {spec['minimum']}")
            if "maximum" in spec and v > spec["maximum"]:
                errs.append(f"{name}: {v} > 최댓값 {spec['maximum']}")
    if errs:
        return errs
    # 중계 템플릿의 환적 방식을 고른 중계거점이 지원하는지 (입력의 transferMethod가 있으면 그것)
    tmethod = (tpl.get("metadata") or {}).get("transferMethod")
    locker_hubs = []
    for name, spec in inputs.items():
        if spec.get("type") != "relayHubRef":
            continue
        method = spec.get("transferMethod") or tmethod
        hub = RELAY_HUBS.get(params.get(name))
        if hub is None or not method:
            continue
        if method not in hub.get("methods", []):
            errs.append(f"{name}: 중계거점 {params[name]}은 환적 방식 {method}를 지원하지 않음 (지원: {hub.get('methods')})")
        if method == "lockerVia":
            locker_hubs.append(params[name])
    # 무인보관함 경유: 고른 보관함이 그 중계거점에 연결되어 있는지
    for name, spec in inputs.items():
        if spec.get("type") == "lockerRef" and name in params and locker_hubs:
            if not any(params[name] in (RELAY_HUBS[h].get("lockers") or []) for h in locker_hubs):
                errs.append(f"{name}: 무인보관함 {params[name]}은 중계거점 {', '.join(locker_hubs)}에 연결되어 있지 않음")
    # 반복 횟수(repeat.count)가 복제 수(replicas.count)보다 작으면 놀게 되는 차량이 생김
    rep = _input_ref((tpl.get("replicas") or {}).get("count"))
    for t in tpl.get("tasks", []):
        cnt = _input_ref((t.get("repeat") or {}).get("count"))
        if rep and cnt and isinstance(params.get(rep), int) and isinstance(params.get(cnt), int):
            if params[cnt] < params[rep]:
                errs.append(f"{cnt}({params[cnt]})가 {rep}({params[rep]})보다 작아 회차를 받지 못하는 차량이 생김")
    return errs


def validate_file(path, schemas, registry, templates, routes=None):
    try:
        doc = yaml.safe_load(Path(path).read_text(encoding="utf-8"))
    except yaml.YAMLError as e:
        return [f"YAML 오류: {e}"]
    if not isinstance(doc, dict) or doc.get("kind") not in KIND_TO_SCHEMA:
        return [f"kind는 {sorted(KIND_TO_SCHEMA)} 중 하나여야 함"]
    schema = schemas[KIND_TO_SCHEMA[doc["kind"]]]
    v = Draft202012Validator(schema, registry=registry, format_checker=FormatChecker())
    errs = [f"{'/'.join(map(str, e.absolute_path)) or '(root)'}: {e.message}"
            for e in sorted(v.iter_errors(doc), key=lambda e: list(map(str, e.absolute_path)))]
    if errs:
        return errs  # 구조가 틀리면 의미 검증은 생략
    if doc["kind"] == "MissionTemplate":
        return check_template(doc)
    if doc["kind"] == "Route":
        return check_route(doc)
    if doc["kind"] == "RelayHubSet":
        return check_relay_hubs(doc, routes)
    if doc["kind"] == "LockerSet":
        return check_lockers(doc)
    if doc["kind"] == "InfraSet":
        return _dup([u["id"] for u in doc["units"]], "이동형 인프라")
    if doc["kind"] == "Fleet":
        return service_rules.check_fleet(doc, SERVICES)
    if doc["kind"] == "ServiceConfig":
        return service_rules.check_service(doc, SERVICES, templates)
    if doc["kind"] == "Assignment":
        return service_rules.check_assignment(doc, SERVICES)
    if doc["kind"] == "OddZoneSet":
        return service_rules.check_odd(doc)
    base = "https://github.com/saint4723/Mission/spec/schema/common.schema.json#/$defs/"
    loc = {k: Draft202012Validator({"$ref": base + k}, registry=registry) for k in ("location", "parcel")}
    return check_spec(doc, templates, routes, loc)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("paths", nargs="*")
    ap.add_argument("--expect-fail", metavar="DIR")
    args = ap.parse_args()
    schemas, registry = load_schemas()
    templates = load_templates()
    routes = load_routes()
    LOCKERS.update(_load_registry("lockers", "LockerSet", "lockers"))
    RELAY_HUBS.update(_load_registry("relay-hubs", "RelayHubSet", "hubs"))
    SERVICES.update(service_rules.load_registry(ROOT))

    if args.expect_fail:
        files = sorted(Path(args.expect_fail).glob("*.y*ml"))
        bad = [f for f in files if not validate_file(f, schemas, registry, templates, routes)]
        for f in files:
            print(("FAIL(통과하면 안 됨) " if f in bad else "ok(예상대로 실패) ") + str(f))
        return 1 if bad else 0

    files = [Path(p) for p in args.paths] or sorted(
        [f for d in ("routes", "lockers", "relay-hubs", "templates", "examples", "odd", "fleet", "services", "assignments", "infra") for f in service_rules.data_files(ROOT, d)])
    failed = 0
    for f in files:
        errs = validate_file(f, schemas, registry, templates, routes)
        print(("FAIL " if errs else "ok   ") + str(f.resolve().relative_to(ROOT)) if f.resolve().is_relative_to(ROOT) else str(f))
        for e in errs:
            print("     - " + e)
        failed += bool(errs)
    if not args.paths:
        shared = service_rules.shared_ids(ROOT)
        for e in shared:
            print("FAIL " + e)
        failed += len(shared)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
