#!/usr/bin/env python3
"""길망 파일(road-network/*.json)을 만든다. 플랫폼이 PBV는 차도로, 배송로봇은 보도로 가는 길과 시간을 계산할 때 쓴다.

자료: Overture Maps의 transportation (OpenStreetMap 기반, ODbL). 지역만 잘라 받으므로 1분쯤 걸린다.

    pip install pyarrow requests
    python tools/road_network.py --release 2026-12-16.0 --bbox 127.22 36.44 127.35 36.55 --out YAML/road-network/sejong.json

릴리스 이름은 https://docs.overturemaps.org/release/ 에서 확인한다. 최근 것만 받을 수 있다.
"""
import argparse
import io
import json
import math
import re
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor

BUCKET = "https://overturemaps-us-west-2.s3.us-west-2.amazonaws.com/"
R = 6_378_137.0

# 차도: 자료에 제한 속도가 없으면 쓰는 값(km/h). 여기 없는 종류(고속도로, 농로, 산책로 등)는 PBV가 다니지 않는다
CAR = {"trunk": 60, "primary": 50, "secondary": 50, "tertiary": 50, "unclassified": 30, "residential": 30, "living_street": 20, "service": 20}
CAR_SKIP = {"parking_aisle", "driveway"}
# 보도: 보행로로 그려진 길. 이면도로와 일반 도로는 옆에 보도가 있다고 보고 넣는다 (자료에 보도가 따로 그려진 곳이 적다)
WALK = {"footway", "pedestrian"}
WALK_BESIDE = {"primary", "secondary", "tertiary", "unclassified", "residential", "living_street", "service"}
WALK_IF_PAVED = {"path", "cycleway"}  # 산길과 자전거 전용 도로를 빼려고, 보행자용이라고 적힌 것만 넣는다


ROAD_COLUMNS = ["id", "subtype", "class", "subclass", "connectors", "road_flags", "road_surface", "access_restrictions", "speed_limits", "geometry", "bbox"]


def fetch(release, bbox, theme="transportation", kind="segment", columns=ROAD_COLUMNS):
    """지역 안의 자료. 파케이 파일에서 필요한 묶음만 읽는다. tools/city_model.py도 쓴다."""
    import pyarrow.compute as pc
    import pyarrow.parquet as pq
    import requests

    west, south, east, north = bbox
    http = requests.Session()
    http.mount("https://", requests.adapters.HTTPAdapter(pool_maxsize=32))

    class Remote(io.RawIOBase):
        def __init__(self, url, size):
            self.url, self.size, self.pos = url, size, 0

        def seekable(self):
            return True

        def readable(self):
            return True

        def tell(self):
            return self.pos

        def seek(self, offset, whence=0):
            self.pos = offset + (0 if whence == 0 else self.pos if whence == 1 else self.size)
            return self.pos

        def read(self, n=-1):
            n = self.size - self.pos if n < 0 else n
            if n == 0:
                return b""
            r = http.get(self.url, headers={"Range": f"bytes={self.pos}-{self.pos + n - 1}"}, timeout=60)
            r.raise_for_status()
            self.pos += len(r.content)
            return r.content

    listing = http.get(BUCKET, params={"list-type": 2, "prefix": f"release/{release}/theme={theme}/type={kind}/"}, timeout=60)
    listing.raise_for_status()
    files = re.findall(r"<Key>([^<]+)</Key>.*?<Size>(\d+)</Size>", listing.text)
    if not files:
        raise SystemExit(f"릴리스 {release}에 자료가 없습니다")
    if "<IsTruncated>true" in listing.text:
        raise SystemExit("파일이 1000개를 넘어 목록이 잘렸습니다")

    def read(item):
        f = pq.ParquetFile(Remote(BUCKET + item[0], int(item[1])), pre_buffer=False)
        col = {f.metadata.schema.column(i).path: i for i in range(f.metadata.num_columns)}
        groups = []
        for g in range(f.metadata.num_row_groups):
            def stat(name):
                return f.metadata.row_group(g).column(col["bbox." + name]).statistics
            if stat("xmin").min <= east and stat("xmax").max >= west and stat("ymin").min <= north and stat("ymax").max >= south:
                groups.append(g)
        if not groups:
            return []
        t = f.read_row_groups(groups, columns=columns)
        b = t["bbox"].combine_chunks()
        inside = pc.and_(pc.and_(pc.less_equal(b.field("xmin"), east), pc.greater_equal(b.field("xmax"), west)),
                         pc.and_(pc.less_equal(b.field("ymin"), north), pc.greater_equal(b.field("ymax"), south)))
        return t.filter(inside).to_pylist()

    with ThreadPoolExecutor(16) as pool:
        return [r for rows in pool.map(read, files) for r in rows]


def linestring(wkb):
    """WKB LineString의 (경도, 위도) 목록"""
    import struct
    end = "<" if wkb[0] == 1 else ">"
    kind, n = struct.unpack_from(end + "II", wkb, 1)
    if kind != 2:
        raise ValueError(f"LineString이 아님: {kind}")
    v = struct.unpack_from(f"{end}{2 * n}d", wkb, 9)
    return list(zip(v[::2], v[1::2]))


def covers(rule, a, b):
    """이 규칙이 조각의 a~b 구간(0~1)에 걸리는지"""
    span = rule.get("between") or [0, 1]
    return span[0] < b - 1e-9 and span[1] > a + 1e-9


def usage(seg, a, b):
    """a~b 구간에서 (정방향 속도, 역방향 속도, 보행 가능). 다닐 수 없으면 0"""
    kind, sub = seg["class"], seg["subclass"]
    flags = {f for r in seg["road_flags"] or [] if covers(r, a, b) for f in r["values"]}
    if "is_under_construction" in flags:
        return 0, 0, False
    ahead = back = kind in CAR and sub not in CAR_SKIP
    foot_named = False
    walk = kind in WALK or kind in WALK_BESIDE and sub not in ("parking_aisle", "link")
    for r in seg["access_restrictions"] or []:
        if not covers(r, a, b):
            continue
        when = r["when"] or {}
        modes, heading = when.get("mode") or [], when.get("heading")
        if "as_private" in (when.get("recognized") or []):
            return 0, 0, False
        if r["access_type"] == "denied":
            if any(when.get(k) for k in ("during", "using", "vehicle")):
                continue  # 시간이나 차종에 따라 다른 제한은 다루지 않는다
            if not modes or {"motor_vehicle", "vehicle", "car"} & set(modes):
                ahead = ahead and heading == "backward"
                back = back and heading == "forward"
            if (not modes or "foot" in modes) and not heading:
                walk = False
        elif "foot" in modes:
            foot_named = True
    if kind in WALK_IF_PAVED:
        walk = foot_named
    if "is_tunnel" in flags and kind not in WALK | WALK_IF_PAVED:
        walk = False
    kph = CAR.get(kind, 0)
    for r in seg["speed_limits"] or []:
        if covers(r, a, b) and r.get("max_speed"):
            kph = r["max_speed"]["value"] * (1.609344 if r["max_speed"]["unit"] == "mph" else 1)
    return round(kph) if ahead else 0, round(kph) if back else 0, walk


def metres(p, q):
    return math.hypot(math.radians(q[0] - p[0]) * math.cos(math.radians((p[1] + q[1]) / 2)), math.radians(q[1] - p[1])) * R


def cut(points, at):
    """선을 길이 비율 at(오름차순, 0과 1 포함)에서 자른다"""
    along = [0.0]
    for p, q in zip(points, points[1:]):
        along.append(along[-1] + metres(p, q))
    total = along[-1] or 1

    def point(d):
        for i in range(1, len(points)):
            if along[i] >= d - 1e-9:
                k = (d - along[i - 1]) / ((along[i] - along[i - 1]) or 1)
                return tuple(points[i - 1][j] + (points[i][j] - points[i - 1][j]) * k for j in (0, 1))
        return points[-1]

    for a, b in zip(at, at[1:]):
        inner = [p for p, d in zip(points, along) if a * total + 0.01 < d < b * total - 0.01]
        yield [point(a * total), *inner, point(b * total)]


def simplify(points, tolerance=1.0):
    """선에서 tolerance 미터 안으로 벗어나는 점을 뺀다 (Douglas-Peucker)"""
    if len(points) < 3:
        return points
    lat = math.radians(points[0][1])
    xy = [(math.radians(p[0] - points[0][0]) * R * math.cos(lat), math.radians(p[1] - points[0][1]) * R) for p in points]
    keep, todo = {0, len(points) - 1}, [(0, len(points) - 1)]
    while todo:
        i, j = todo.pop()
        dx, dy = xy[j][0] - xy[i][0], xy[j][1] - xy[i][1]
        size = dx * dx + dy * dy
        worst, far = 0, None
        for k in range(i + 1, j):
            t = max(0, min(1, ((xy[k][0] - xy[i][0]) * dx + (xy[k][1] - xy[i][1]) * dy) / size)) if size else 0
            d = math.hypot(xy[k][0] - xy[i][0] - t * dx, xy[k][1] - xy[i][1] - t * dy)
            if d > worst:
                worst, far = d, k
        if worst > tolerance:
            keep.add(far)
            todo += [(i, far), (far, j)]
    return [points[k] for k in sorted(keep)]


def edges_of(segments):
    """갈림길 사이의 선: [시작 연결점, 끝 연결점, 정방향 속도, 역방향 속도, 보행, 점들]"""
    out = []
    for s in segments:
        conn = sorted(((c["at"], c["connector_id"]) for c in s["connectors"]), key=lambda c: c[0])
        at = [c[0] for c in conn]
        if len(at) < 2 or at[0] > 1e-9 or at[-1] < 1 - 1e-9:
            continue
        for (a, u), (b, v), line in zip(conn, conn[1:], cut(linestring(s["geometry"]), at)):
            ahead, back, walk = usage(s, a, b)
            if ahead or back or walk:
                out.append([u, v, ahead, back, walk, line])
    return out


def merge(edges):
    """갈림길이 아닌 연결점에서 성질이 같은 두 선을 잇는다"""
    at = defaultdict(set)
    for i, e in enumerate(edges):
        at[e[0]].add(i)
        at[e[1]].add(i)
    for node in list(at):
        if len(at[node]) != 2:
            continue
        i, j = at[node]
        a, b = edges[i], edges[j]
        if a[0] == node:
            a = [a[1], a[0], a[3], a[2], a[4], a[5][::-1]]
        if b[1] == node:
            b = [b[1], b[0], b[3], b[2], b[4], b[5][::-1]]
        if a[2:5] != b[2:5] or a[0] == node or b[1] == node or a[0] == b[1]:
            continue
        edges[i] = [a[0], b[1], *a[2:5], a[5] + b[5][1:]]
        edges[j] = None
        at[b[1]].discard(j)
        at[b[1]].add(i)
        del at[node]
    return [e for e in edges if e]


def reach(edges):
    """서로 오갈 수 있는 가장 큰 덩어리만 남긴다. 떨어진 길에 차량이 갇히지 않게 하려는 것이다"""
    def largest(links):
        """강하게 이어진 가장 큰 점 묶음 (Kosaraju)"""
        fwd, rev = defaultdict(list), defaultdict(list)
        for u, v in links:
            fwd[u].append(v)
            rev[v].append(u)
        order, seen = [], set()
        for start in list(fwd):
            if start in seen:
                continue
            seen.add(start)
            stack = [(start, iter(fwd[start]))]
            while stack:
                for n in stack[-1][1]:
                    if n not in seen:
                        seen.add(n)
                        stack.append((n, iter(fwd[n])))
                        break
                else:
                    order.append(stack.pop()[0])
        best, done = set(), set()
        for start in reversed(order):
            if start in done:
                continue
            group, todo = {start}, [start]
            done.add(start)
            while todo:
                for n in rev[todo.pop()]:
                    if n not in done:
                        done.add(n)
                        group.add(n)
                        todo.append(n)
            if len(group) > len(best):
                best = group
        return best

    car = largest([(u, v) for u, v, a, _, _, _ in edges if a] + [(v, u) for u, v, _, b, _, _ in edges if b])
    walk = largest([p for u, v, _, _, w, _ in edges if w for p in ((u, v), (v, u))])
    out = []
    for u, v, a, b, w, line in edges:
        in_car, in_walk = u in car and v in car, u in walk and v in walk
        e = [u, v, a if in_car else 0, b if in_car else 0, w and in_walk, line]
        if e[2] or e[3] or e[4]:
            out.append(e)
    return out


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--release", required=True)
    p.add_argument("--bbox", type=float, nargs=4, required=True, metavar=("서", "남", "동", "북"))
    p.add_argument("--out", required=True)
    a = p.parse_args()
    edges = merge(reach(edges_of(r for r in fetch(a.release, a.bbox) if r["subtype"] == "road")))
    ids, rows = {}, []
    for u, v, ahead, back, walk, line in sorted(edges, key=lambda e: (e[5][0], e[5][-1], e[0], e[1])):
        flat, last = [], (0, 0)
        for lon, lat in simplify(line):  # 위도, 경도를 1e-6도 단위 정수로, 두 번째 점부터는 앞 점과의 차이로 적는다
            now = (round(lat * 1e6), round(lon * 1e6))
            flat += [now[0] - last[0], now[1] - last[1]]
            last = now
        rows.append([ids.setdefault(u, len(ids)), ids.setdefault(v, len(ids)), ahead, back, int(walk), flat])
    head = {
        "source": f"Overture Maps {a.release} transportation, © OpenStreetMap contributors, Overture Maps Foundation",
        "license": "ODbL-1.0 (https://opendatacommons.org/licenses/odbl/1-0/)",
        "bbox": a.bbox,
        "columns": ["시작 점", "끝 점", "정방향 km/h (0이면 PBV가 못 감)", "역방향 km/h", "배송로봇이 다닐 수 있음", "점들 (위도, 경도, 1e-6도, 앞 점과의 차이)"],
    }
    with open(a.out, "w", encoding="utf-8") as f:
        f.write(json.dumps(head, ensure_ascii=False, indent=1)[:-2] + ',\n "edges": [\n')
        f.write(",\n".join(json.dumps(r, separators=(",", ":")) for r in rows) + "\n]}\n")
    km = [sum(sum(metres(x, y) for x, y in zip(e[5], e[5][1:])) for e in edges if ok(e)) / 1000 for ok in (lambda e: e[2] or e[3], lambda e: e[4])]
    print(f"{a.out}: 점 {len(ids)}개, 선 {len(rows)}개, 차도 {km[0]:.0f}km, 보행 {km[1]:.0f}km")


if __name__ == "__main__":
    main()
