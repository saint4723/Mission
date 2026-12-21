"""차량 등록(Fleet), 서비스 설정(ServiceConfig), 할당(Assignment) 파일의 의미 검증.

validate.py가 부른다. 브라우저 에디터(scenario-editor/web/src/rules.js)도 같은 규칙을 쓰므로 함께 고친다.
- 차량 등록: 거점·차량 id 중복, 차량의 home이 sites에 있는지, 차량 종류에 맞는 능력이 있는지
- 서비스 설정: 운영 시간 from < to, 가상 정류장 id 중복, 배송 거점이 차량 등록의 거점(robotBase)인지, 템플릿이 있는지
- 할당: 기간, 차량·서비스가 있는지, 차량 종류가 서비스에 맞는지, 같은 차량이 같은 시간에 두 서비스에 겹치는지
"""
from pathlib import Path

import yaml

DAYS = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]
# 서비스 종류별로 차량이 갖춰야 할 능력
SERVICE_NEEDS = {
    "pbvRoute": ("pbv", {"navigate.road", "passenger.board", "passenger.carry"}),
    "drt": ("pbv", {"navigate.road", "passenger.board", "passenger.carry"}),
    "robotDelivery": ("robot", {"navigate.sidewalk", "cargo.carry"}),
}
AGENT_NEEDS = {"pbv": {"navigate.road"}, "robot": {"navigate.sidewalk"}}


def _docs(root, folder, kind):
    for p in sorted((Path(root) / folder).glob("*.y*ml")):
        try:
            doc = yaml.safe_load(p.read_text(encoding="utf-8"))
        except yaml.YAMLError:
            continue
        if isinstance(doc, dict) and doc.get("kind") == kind:
            yield doc


def load_registry(root):
    """저장소 전체의 거점·차량·서비스 설정 (참조 확인용)."""
    sites, agents, services = {}, {}, {}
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
    return {"sites": sites, "agents": agents, "services": services}


def _dup(ids, what):
    dup = sorted({i for i in ids if ids.count(i) > 1})
    return [f"{what} id 중복: {dup}"] if dup else []


def _minutes(hhmm):
    h, m = hhmm.split(":")
    return int(h) * 60 + int(m)


def check_fleet(doc):
    sites = doc.get("sites") or []
    agents = doc.get("agents") or []
    errs = _dup([s["id"] for s in sites], "거점") + _dup([a["id"] for a in agents], "차량")
    site_ids = {s["id"] for s in sites}
    for a in agents:
        if a.get("home") and a["home"] not in site_ids:
            errs.append(f"{a['id']}.home: sites에 없는 거점 '{a['home']}'")
        need = AGENT_NEEDS.get(a["type"], set()) - set(a["capabilities"])
        if need:
            errs.append(f"{a['id']}: {a['type']} 차량에 필요한 능력 없음 {sorted(need)}")
    return errs


def check_service(doc, registry, templates):
    errs = []
    for i, h in enumerate(doc.get("hours") or []):
        if _minutes(h["from"]) >= _minutes(h["to"]):
            errs.append(f"hours/{i}: 시작 {h['from']}이 끝 {h['to']}보다 늦거나 같음")
    names = {name for (name, _ver) in templates}
    if doc["serviceType"] == "drt":
        drt = doc["drt"]
        stops = drt.get("virtualStops") or []
        errs += _dup([s["id"] for s in stops], "가상 정류장")
        if drt["pickupMode"] == "virtualStops" and not stops:
            errs.append("drt.virtualStops: 가상 정류장 방식인데 정류장이 없음")
        tpl = drt.get("template", "drt-trip")
        if tpl not in names:
            errs.append(f"drt.template: templates/에 없는 템플릿 '{tpl}'")
    else:
        rd = doc["robotDelivery"]
        for h in rd["hubs"]:
            site = registry["sites"].get(h)
            if site is None:
                errs.append(f"robotDelivery.hubs: fleet/에 없는 거점 '{h}'")
            elif site.get("kind") != "robotBase":
                errs.append(f"robotDelivery.hubs: '{h}'는 로봇 거점(robotBase)이 아님")
        tpl = rd.get("template", "robot-parcel-delivery")
        if tpl not in names:
            errs.append(f"robotDelivery.template: templates/에 없는 템플릿 '{tpl}'")
    return errs


def _slots(entry):
    """할당 항목이 차지하는 (요일, 시작분, 끝분) 목록. 요일·시간이 없으면 매일 종일."""
    days = entry.get("days") or DAYS
    start = _minutes(entry["from"]) if "from" in entry else 0
    end = _minutes(entry["to"]) if "to" in entry else 24 * 60
    return [(d, start, end) for d in days]


def check_assignment(doc, registry, routes):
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
        if kind == "pbvRoute":
            if ref not in routes:
                errs.append(f"{where}.service: routes/에 없는 노선 '{ref}'")
        else:
            svc = registry["services"].get(ref)
            want = {"drt": "drt", "robotDelivery": "robot-delivery"}[kind]
            if svc is None:
                errs.append(f"{where}.service: services/에 없는 서비스 '{ref}'")
            elif svc.get("serviceType") != want:
                errs.append(f"{where}.service: '{ref}'는 {svc.get('serviceType')} 서비스라 {kind}에 쓸 수 없음")
        agent_type, caps = SERVICE_NEEDS[kind]
        for aid in e["agents"]:
            a = registry["agents"].get(aid)
            if a is None:
                errs.append(f"{where}.agents: fleet/에 없는 차량 '{aid}'")
                continue
            if a.get("type") != agent_type:
                errs.append(f"{where}.agents: {aid}는 {a.get('type')}라 {kind} 서비스에 쓸 수 없음")
            elif not caps <= set(a.get("capabilities") or []):
                errs.append(f"{where}.agents: {aid}에 필요한 능력 없음 {sorted(caps - set(a.get('capabilities') or []))}")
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
