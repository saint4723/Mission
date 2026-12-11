#!/usr/bin/env python3
"""임무 정의 파일 검증 도구.

1) JSON Schema 검증 (spec/schema/)
2) 스키마로 표현하기 어려운 의미 검증
   - 템플릿: 태스크 id 중복, after/sync/sameAgentAs 참조, 선후 순환, ${inputs.*} 참조, 예외 규칙 target
   - 명세: 템플릿(이름+버전) 존재, 필수 파라미터 누락, 정의되지 않은 파라미터,
           파라미터 타입과 범위, routeRef·relayHubRef·lockerRef가 실제로 있는지, 반복 횟수 >= 복제 수,
           중계 템플릿의 환적 방식(metadata.transferMethod)을 고른 중계거점이 지원하는지
   - 노선: 정류장 id 중복
   - 중계거점: id 중복, 연결된 무인보관함(lockers/)과 정류장(routes/)이 있는지
   - 무인보관함: id 중복

사용법:
  python tools/validate.py                      # routes/, lockers/, relay-hubs/, templates/, examples/ 전체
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

ROOT = Path(__file__).resolve().parent.parent
SCHEMA_DIR = ROOT / "spec" / "schema"
KIND_TO_SCHEMA = {
    "MissionTemplate": "mission-template.schema.json",
    "MissionSpec": "mission-spec.schema.json",
    "Route": "route.schema.json",
    "RelayHubSet": "relay-hubs.schema.json",
    "LockerSet": "lockers.schema.json",
}
NOTIFY_TARGETS = {"affected", "operator", "passengers", "customer"}
INPUT_REF = re.compile(r"\$\{inputs\.([a-zA-Z0-9]+)")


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
    for p in sorted((ROOT / "routes").glob("*.y*ml")):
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


def check_relay_hubs(doc, routes=None):
    hubs = doc.get("hubs", [])
    errs = _dup([h["id"] for h in hubs], "중계거점")
    stops = {s.get("id") for r in (routes or {}).values() for s in (r.get("stops") or []) + (r.get("returnStops") or [])}
    for h in hubs:
        for lk in h.get("lockers", []):
            if lk not in LOCKERS:
                errs.append(f"{h['id']}.lockers: lockers/에 없는 무인보관함 '{lk}'")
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
    routes = routes or {}
    t = doc.get("template", {})
    key = (t.get("name"), str(t.get("version")))
    tpl = templates.get(key)
    if tpl is None:
        return [f"템플릿을 찾을 수 없음: {key[0]}@{key[1]} (templates/ 확인)"]
    errs = []
    inputs = tpl.get("inputs") or {}
    params = doc.get("params") or {}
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
    # 중계 템플릿의 환적 방식을 고른 중계거점이 지원하는지
    method = (tpl.get("metadata") or {}).get("transferMethod")
    if method:
        for name, spec in inputs.items():
            hub = RELAY_HUBS.get(params.get(name)) if spec.get("type") == "relayHubRef" else None
            if hub is not None and method not in hub.get("methods", []):
                errs.append(f"{name}: 중계거점 {params[name]}은 이 템플릿의 환적 방식 {method}를 지원하지 않음 (지원: {hub.get('methods')})")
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
        return _dup([lk["id"] for lk in doc["lockers"]], "무인보관함")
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

    if args.expect_fail:
        files = sorted(Path(args.expect_fail).glob("*.y*ml"))
        bad = [f for f in files if not validate_file(f, schemas, registry, templates, routes)]
        for f in files:
            print(("FAIL(통과하면 안 됨) " if f in bad else "ok(예상대로 실패) ") + str(f))
        return 1 if bad else 0

    files = [Path(p) for p in args.paths] or sorted(
        [f for d in ("routes", "lockers", "relay-hubs", "templates", "examples") for f in (ROOT / d).glob("*.y*ml")])
    failed = 0
    for f in files:
        errs = validate_file(f, schemas, registry, templates, routes)
        print(("FAIL " if errs else "ok   ") + str(f.resolve().relative_to(ROOT)) if f.resolve().is_relative_to(ROOT) else str(f))
        for e in errs:
            print("     - " + e)
        failed += bool(errs)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
