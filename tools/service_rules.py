"""ODD 구역(OddZoneSet), 차량 등록(Fleet), 서비스 설정(ServiceConfig), 할당(Assignment) 파일의 의미 검증.

validate.py가 부른다. 브라우저 에디터(scenario-editor/web/src/rules.js)도 같은 규칙을 쓰므로 함께 고친다.
- ODD 구역: 구역 id 중복
- 차량 등록: 거점·차량 id 중복, 차량의 home이 sites에 있는지, 차량 종류에 맞는 능력이 있는지, ODD 구역이 있는지
- 서비스 설정: 운영 시간 from < to, ODD 구역이 있는지, 템플릿이 있는지
  PBV 노선 서비스: 노선이 있는지, 노선의 ODD 구역이 서비스 ODD에 들어 있는지, 차고지가 차량 등록의 차고지(depot)인지
  호출형 DRT: 정차 금지 구역 id 중복, 요청당 최대 인원을 태울 차량이 있는지  배송로봇: 배송 거점이 차량 등록의 거점(robotBase)인지
  연계 배송: 중계거점이 relay-hubs/에 있는지, 환적 방식마다 그 방식을 쓸 수 있는 거점이 있는지,
             간선으로 쓰는 노선 서비스가 중계거점 두 곳에 서는지
- 파일끼리: 거점·차량·ODD 구역·중계거점·무인보관함 id가 다른 파일과 겹치는지 (저장소 전체를 검사할 때)
- 할당: 기간, 차량·서비스가 있는지, 차량 종류가 서비스에 맞는지, 차량 ODD가 서비스 ODD를 덮는지
  (연계 배송은 도로와 보도를 나눠 맡으므로 서비스 구역 가운데 하나만 다녀도 된다),
  호출형 DRT 차량 정원이 요청당 최대 인원 이상인지,
  같은 차량이 같은 시간에 두 서비스에 겹치는지
"""
from pathlib import Path

import yaml

DAYS = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]
# 서비스 종류별로 쓸 수 있는 차량 종류와 그 차량이 갖춰야 할 능력
SERVICE_NEEDS = {
    "pbvRoute": {"pbv": {"navigate.road", "passenger.board", "passenger.carry"}},
    "drt": {"pbv": {"navigate.road", "passenger.board", "passenger.carry"}},
    "robotDelivery": {"robot": {"navigate.sidewalk", "cargo.carry"}},
    "pbvDelivery": {"pbv": {"navigate.road", "cargo.carry", "cargo.lock", "cargo.unload"}},
    "relayDelivery": {"pbv": {"navigate.road"}, "robot": {"navigate.sidewalk", "cargo.carry"}},
}
AGENT_NEEDS = {"pbv": {"navigate.road"}, "robot": {"navigate.sidewalk"}}
# 할당 항목 종류 → 서비스 설정의 serviceType
SERVICE_TYPE_OF_KIND = {"pbvRoute": "pbv-route", "drt": "drt", "robotDelivery": "robot-delivery", "pbvDelivery": "pbv-delivery", "relayDelivery": "relay-delivery"}
DEFAULT_TEMPLATE = {"pbv-route": "pbv-fixed-route", "drt": "drt-trip", "robot-delivery": "robot-parcel-delivery", "pbv-delivery": "pbv-parcel-delivery"}
BLOCK = {"pbv-route": "pbvRoute", "drt": "drt", "robot-delivery": "robotDelivery", "pbv-delivery": "pbvDelivery", "relay-delivery": "relayDelivery"}
# 환적 방식마다 필요한 거점: (방식, 그 방식을 쓸 수 있어야 하는 거점 수). 보관함 경유는 도착지에서 현장요원이 꺼낸다
METHOD_HUBS = {
    "staffManual": [("staffManual", 2)],
    "lockerVia": [("lockerVia", 1), ("staffManual", 1)],
    "robotBoarding": [("robotBoarding", 2)],
}
METHOD_LABEL = {"staffManual": "현장요원 수작업", "lockerVia": "무인보관함 경유", "robotBoarding": "로봇 탑승"}
TIME_LABEL = {"day": "주간", "night": "야간"}
WEATHER_LABEL = {"clear": "맑음", "rain": "비", "snow": "눈", "fog": "안개"}


def data_files(root, folder):
    """설정 파일 목록. 서비스 에디터의 저장 폴더인 YAML/<folder>와 저장소 최상위 <folder>를 모두 읽는다."""
    root = Path(root)
    return [p for d in (root / "YAML" / folder, root / folder) for p in sorted(d.glob("*.y*ml"))]


def _docs(root, folder, kind):
    for p in data_files(root, folder):
        try:
            doc = yaml.safe_load(p.read_text(encoding="utf-8"))
        except yaml.YAMLError:
            continue
        if isinstance(doc, dict) and doc.get("kind") == kind:
            yield doc


def load_registry(root):
    """저장소 전체의 ODD 구역·노선·거점·차량·서비스 설정 (참조 확인용)."""
    sites, agents, services, zones, routes, hubs, lockers = {}, {}, {}, {}, {}, {}, {}
    for doc in _docs(root, "lockers", "LockerSet"):
        for lk in doc.get("lockers") or []:
            if isinstance(lk, dict) and lk.get("id"):
                lockers[lk["id"]] = lk
    for doc in _docs(root, "relay-hubs", "RelayHubSet"):
        for h in doc.get("hubs") or []:
            if isinstance(h, dict) and h.get("id"):
                hubs[h["id"]] = h
    for doc in _docs(root, "odd", "OddZoneSet"):
        for z in doc.get("zones") or []:
            if isinstance(z, dict) and z.get("id"):
                zones[z["id"]] = z
    for doc in _docs(root, "routes", "Route"):
        rid = (doc.get("metadata") or {}).get("id")
        if rid:
            routes[rid] = doc
    for doc in _docs(root, "fleet", "Fleet"):
        for s in doc.get("sites") or []:
            if isinstance(s, dict) and s.get("id"):
                sites[s["id"]] = s
        for a in doc.get("agents") or []:
            if isinstance(a, dict) and a.get("id"):
                agents[a["id"]] = a
    for doc in _docs(root, "services", "ServiceConfig"):
        sid = (doc.get("metadata") or {}).get("id")
        if sid:
            services[sid] = doc
    return {"sites": sites, "agents": agents, "services": services, "zones": zones, "routes": routes, "relayHubs": hubs, "lockers": lockers}


# 여러 파일에 나누어 적어도 저장소 전체에서 하나뿐이어야 하는 id: (폴더, 문서 종류, 목록 이름, 부르는 말)
SHARED = [("fleet", "Fleet", "sites", "거점"), ("fleet", "Fleet", "agents", "차량"), ("odd", "OddZoneSet", "zones", "ODD 구역"),
          ("relay-hubs", "RelayHubSet", "hubs", "중계거점"), ("lockers", "LockerSet", "lockers", "무인보관함"),
          ("infra", "InfraSet", "units", "이동형 인프라")]


def shared_ids(root):
    """서로 다른 파일에 함께 있는 id. 문서 id가 같은 파일은 플랫폼이 앞의 것만 읽으므로 뒤의 것은 보지 않는다."""
    errs = []
    for folder, kind, key, what in SHARED:
        docs, where = set(), {}
        for p in data_files(root, folder):
            try:
                doc = yaml.safe_load(p.read_text(encoding="utf-8"))
            except yaml.YAMLError:
                continue
            if not isinstance(doc, dict) or doc.get("kind") != kind:
                continue
            did = (doc.get("metadata") or {}).get("id")
            if did in docs:
                continue
            docs.add(did)
            for x in doc.get(key) or []:
                if isinstance(x, dict) and x.get("id"):
                    where.setdefault(x["id"], set()).add(p.relative_to(root).as_posix())
        errs += [f"{what} id 중복: {i} ({', '.join(sorted(ps))}에 모두 있음)" for i, ps in where.items() if len(ps) > 1]
    return errs


def _dup(ids, what):
    dup = sorted({i for i in ids if ids.count(i) > 1})
    return [f"{what} id 중복: {dup}"] if dup else []


def _minutes(hhmm):
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


def _zone_refs(odd, registry, where):
    return [f"{where}: odd/에 없는 ODD 구역 '{z}'" for z in (odd or {}).get("zones", []) if z not in registry["zones"]]


def odd_gaps(agent, svc):
    """차량 ODD가 서비스 ODD를 덮지 못하는 점들."""
    if svc.get("serviceType") != "relay-delivery" or not svc.get("odd") or not agent.get("odd"):
        return _odd_gaps(agent, svc)
    shared = [z for z in svc["odd"]["zones"] if z in agent["odd"]["zones"]]
    if not shared:
        return [f"구역 {', '.join(svc['odd']['zones'])} 중 다닐 수 있는 곳이 없음"]
    return _odd_gaps(agent, {"odd": {**svc["odd"], "zones": shared}})


def _odd_gaps(agent, svc):
    """차량 ODD가 서비스 ODD를 덮지 못하는 점들. 차량이 시간대·날씨를 적지 않았으면 제한 없음으로 본다."""
    need = svc.get("odd")
    if not need:
        return []
    have = agent.get("odd")
    if not have:
        return ["차량 ODD가 없음"]
    gaps = []
    zones = [z for z in need["zones"] if z not in have["zones"]]
    if zones:
        gaps.append(f"구역 {', '.join(zones)} 운행 불가")
    for key, label in (("timeOfDay", TIME_LABEL), ("weather", WEATHER_LABEL)):
        if key in have:
            miss = [label[v] for v in need.get(key, []) if v not in have[key]]
            if miss:
                gaps.append(f"{', '.join(miss)} 운행 불가")
    return gaps


def check_odd(doc):
    return _dup([z["id"] for z in doc["zones"]], "ODD 구역")


def check_fleet(doc, registry):
    sites = doc.get("sites") or []
    agents = doc.get("agents") or []
    errs = _dup([s["id"] for s in sites], "거점") + _dup([a["id"] for a in agents], "차량")
    site_ids = {s["id"] for s in sites}
    for a in agents:
        if a.get("home") and a["home"] not in site_ids and a["home"] not in registry["sites"]:
            errs.append(f"{a['id']}.home: 등록되지 않은 거점 '{a['home']}'")
        need = AGENT_NEEDS.get(a["type"], set()) - set(a["capabilities"])
        if need:
            errs.append(f"{a['id']}: {a['type']} 차량에 필요한 능력 없음 {sorted(need)}")
        errs += _zone_refs(a.get("odd"), registry, f"{a['id']}.odd")
    return errs


def check_service(doc, registry, templates):
    errs = []
    for i, h in enumerate(doc.get("hours") or []):
        if _minutes(h["from"]) >= _minutes(h["to"]):
            errs.append(f"hours/{i}: 시작 {h['from']}이 끝 {h['to']}보다 늦거나 같음")
    errs += _zone_refs(doc.get("odd"), registry, "odd")
    names = {name for (name, _ver) in templates}
    st = doc["serviceType"]
    block = doc[BLOCK[st]]
    if st == "pbv-route":
        route = registry["routes"].get(block["route"])
        if route is None:
            errs.append(f"pbvRoute.route: routes/에 없는 노선 '{block['route']}'")
        elif doc.get("odd") and route.get("odd") not in doc["odd"]["zones"]:
            errs.append(f"odd.zones: 노선의 ODD 구역 '{route.get('odd')}'이 없음")
        if "depot" in block:
            site = registry["sites"].get(block["depot"])
            if site is None:
                errs.append(f"pbvRoute.depot: fleet/에 없는 차고지 '{block['depot']}'")
            elif site.get("kind") != "depot":
                errs.append(f"pbvRoute.depot: '{block['depot']}'는 차고지(depot)가 아님")
    elif st == "drt":
        errs += _dup([z["id"] for z in block.get("noStopZones") or []], "정차 금지 구역")
        party = block.get("maxPartySize")
        caps = [a.get("passengerCapacity", 0) for a in registry["agents"].values() if a.get("type") == "pbv"]
        if party and caps and party > max(caps):
            errs.append(f"drt.maxPartySize: 요청당 최대 인원 {party}명을 태울 수 있는 등록 차량이 없음 (최대 정원 {max(caps)}명)")
    elif st == "pbv-delivery":
        errs += _dup([z["id"] for z in block.get("noStopZones") or []], "정차 금지 구역")
    elif st == "relay-delivery":
        return errs + _check_relay(doc, registry)
    else:
        for h in block["hubs"]:
            site = registry["sites"].get(h)
            if site is None:
                errs.append(f"robotDelivery.hubs: fleet/에 없는 거점 '{h}'")
            elif site.get("kind") != "robotBase":
                errs.append(f"robotDelivery.hubs: '{h}'는 로봇 거점(robotBase)이 아님")
        errs += _dup([s["id"] for s in block.get("stores") or []], "가맹점")
        errs += [f"robotDelivery.lockers: lockers/에 없는 무인보관함 '{lk}'" for lk in block.get("lockers") or [] if lk not in registry["lockers"]]
    tpl = block.get("template", DEFAULT_TEMPLATE[st])
    if tpl not in names:
        errs.append(f"{BLOCK[st]}.template: templates/에 없는 템플릿 '{tpl}'")
    return errs


def _check_relay(doc, registry):
    block = doc["relayDelivery"]
    errs = [f"relayDelivery.relayHubs: relay-hubs/에 없는 중계거점 '{h}'" for h in block["relayHubs"] if h not in registry["relayHubs"]]
    if errs:
        return errs
    hubs = [registry["relayHubs"][h] for h in block["relayHubs"]]
    methods = [m for m in block["transferMethods"] if m in METHOD_HUBS]  # 직접 환적(direct)은 더 쓰지 않는다
    if not methods:
        errs.append("relayDelivery.transferMethods: 쓸 수 있는 환적 방식이 없음 (직접 환적은 더 쓰지 않음)")
    for m in methods:
        if len(hubs) < sum(n for _, n in METHOD_HUBS[m]) or any(sum(need in h["methods"] for h in hubs) < n for need, n in METHOD_HUBS[m]):
            want = ", ".join(f"{METHOD_LABEL[need]} 거점 {n}곳" for need, n in METHOD_HUBS[m])
            errs.append(f"relayDelivery.transferMethods: {METHOD_LABEL[m]}에 필요한 중계거점이 모자람 (서로 다른 {want})")
    for t in block.get("trunkRoutes") or []:
        svc = registry["services"].get(t)
        if svc is None or svc.get("serviceType") != "pbv-route":
            errs.append(f"relayDelivery.trunkRoutes: 간선으로 쓸 노선 서비스가 없음 '{t}'")
            continue
        route = registry["routes"].get((svc.get("pbvRoute") or {}).get("route"))
        if route is None:
            continue  # 노선이 없는 것은 그 서비스에서 알려 준다
        stops = {s["id"] for s in (route.get("stops") or []) + (route.get("returnStops") or [])}
        if len({h.get("stop") for h in hubs} & stops) < 2:
            errs.append(f"relayDelivery.trunkRoutes: '{t}'의 노선이 서비스의 중계거점 두 곳에 서지 않음 (중계거점의 정류장을 확인)")
    return errs


def _slots(entry):
    """할당 항목이 차지하는 (요일, 시작분, 끝분) 목록. 요일·시간이 없으면 매일 종일."""
    days = entry.get("days") or DAYS
    start = _minutes(entry["from"]) if "from" in entry else 0
    end = _minutes(entry["to"]) if "to" in entry else 24 * 60
    return [(d, start, end) for d in days]


def check_assignment(doc, registry):
    errs = []
    if doc["validFrom"] > doc["validTo"]:
        errs.append(f"validFrom({doc['validFrom']})이 validTo({doc['validTo']})보다 늦음")
    used = {}  # 차량 id → [(요일, 시작, 끝, 항목 번호)]
    for i, e in enumerate(doc["entries"]):
        kind, ref = e["service"]["kind"], e["service"]["ref"]
        where = f"entries/{i}"
        if "from" in e and _minutes(e["from"]) >= _minutes(e["to"]):
            errs.append(f"{where}: 시작 {e['from']}이 끝 {e['to']}보다 늦거나 같음")
            continue
        svc = registry["services"].get(ref)
        want = SERVICE_TYPE_OF_KIND[kind]
        if svc is None:
            errs.append(f"{where}.service: services/에 없는 서비스 '{ref}'")
        elif svc.get("serviceType") != want:
            errs.append(f"{where}.service: '{ref}'는 {svc.get('serviceType')} 서비스라 {kind}에 쓸 수 없음")
            svc = None
        needs = SERVICE_NEEDS[kind]
        for aid in e["agents"]:
            a = registry["agents"].get(aid)
            if a is None:
                errs.append(f"{where}.agents: fleet/에 없는 차량 '{aid}'")
                continue
            fits = a.get("type") in needs
            caps = needs.get(a.get("type"), set())
            if not fits:
                errs.append(f"{where}.agents: {aid}는 {a.get('type')}라 {kind} 서비스에 쓸 수 없음")
            elif not caps <= set(a.get("capabilities") or []):
                errs.append(f"{where}.agents: {aid}에 필요한 능력 없음 {sorted(caps - set(a.get('capabilities') or []))}")
            elif kind == "relayDelivery" and not {"cargo.carry", "robot.carry"} & set(a["capabilities"]):
                errs.append(f"{where}.agents: {aid}는 화물(cargo.carry)도 로봇(robot.carry)도 실을 수 없음")
            if svc is not None and fits and kind == "drt":
                party = svc["drt"].get("maxPartySize")
                if party and a.get("passengerCapacity", 0) < party:
                    errs.append(f"{where}.agents: {aid} 정원 {a.get('passengerCapacity')}명 < 요청당 최대 인원 {party}명")
            if svc is not None and fits:
                for g in odd_gaps(a, svc):
                    errs.append(f"{where}.agents: {aid} ODD 불일치: {g}")
            for d, s, t in _slots(e):
                for d2, s2, t2, j in used.get(aid, []):
                    if d == d2 and s < t2 and s2 < t:
                        errs.append(f"{where}.agents: {aid}가 entries/{j}와 {d} 시간대가 겹침")
                        break
                else:
                    continue
                break
            used.setdefault(aid, []).extend((d, s, t, i) for d, s, t in _slots(e))
    return errs
