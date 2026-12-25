#!/usr/bin/env python3
"""3D 관제(ops-3d)가 그리는 도시 자료를 만든다: 건물(바닥 모양, 높이, 이름), 물, 녹지, 동 이름.

자료: Overture Maps 가운데 OpenStreetMap에서 온 것만 쓴다(ODbL). 지역만 잘라 받으므로 1분쯤 걸린다.

    pip install pyarrow requests
    python tools/city_model.py --release 2026-12-16.0 --bbox 127.22 36.44 127.35 36.55 --out ops-3d/city/sejong.json

릴리스 이름은 https://docs.overturemaps.org/release/ 에서 확인한다. 최근 것만 받을 수 있다.
"""
import argparse
import json
import struct
from concurrent.futures import ThreadPoolExecutor

from road_network import fetch, simplify

FLOOR_M = 3.0
# 자료에 높이도 층수도 없을 때 쓰는 층수 (어림값)
FLOORS = {"apartments": 15, "office": 6, "commercial": 4, "retail": 3, "school": 4, "university": 5, "dormitory": 5, "public": 4, "civic": 4, "hospital": 6,
          "industrial": 3, "warehouse": 3, "kindergarten": 2, "church": 3, "parking": 4, "greenhouse": 1, "roof": 1, "shelter": 1, "detached": 2, "house": 2}
# 바닥에 칠할 것: 자료의 class → 색 종류
GREEN = {"park": "park", "village_green": "park", "garden": "park", "grass": "park", "golf_course": "park", "fairway": "park", "green": "park", "rough": "park", "pitch": "pitch", "track": "pitch",
         "playground": "park", "wood": "forest", "forest": "forest", "scrub": "forest", "grassland": "park", "heath": "park",
         "farmland": "farm", "meadow": "farm", "orchard": "farm", "cemetery": "park"}


def polygons(wkb):
    """WKB Polygon이나 MultiPolygon의 [[고리, ...], ...]. 다른 모양이면 빈 목록"""
    def read(at):
        end = "<" if wkb[at] == 1 else ">"
        kind, n = struct.unpack_from(end + "II", wkb, at + 1)
        at += 9
        if kind == 3:
            rings = []
            for _ in range(n):
                size, = struct.unpack_from(end + "I", wkb, at)
                v = struct.unpack_from(f"{end}{2 * size}d", wkb, at + 4)
                at += 4 + 16 * size
                rings.append(list(zip(v[::2], v[1::2])))
            return [rings], at
        if kind == 6:
            out = []
            for _ in range(n):
                part, at = read(at)
                out += part
            return out, at
        return [], at
    return read(0)[0]


def flat(ring, tolerance):
    """고리를 위도, 경도의 1e-6도 정수로, 두 번째 점부터는 앞 점과의 차이로 적는다. 끝 점(시작 점과 같음)은 뺀다"""
    half = len(ring) // 2  # 닫힌 선은 둘로 나누어야 줄일 수 있다
    points = (simplify(ring[:half + 1], tolerance) + simplify(ring[half:], tolerance)[1:])[:-1]
    out, last = [], (0, 0)
    for lon, lat in points:
        now = (round(lat * 1e6), round(lon * 1e6))
        out += [now[0] - last[0], now[1] - last[1]]
        last = now
    return out if len(points) > 2 else None


def shapes(row, tolerance):
    for rings in polygons(row["geometry"]):
        rings = [r for r in (flat(r, tolerance) for r in rings) if r]
        if rings:
            yield rings


def from_osm(row):
    return all(s["dataset"] == "OpenStreetMap" for s in row["sources"])


def name(row):
    return (row["names"] or {}).get("primary") or ""


def height(row):
    """(높이 m, 자료에 있던 값인지)"""
    if row["height"]:
        return round(row["height"]), 1
    if row["num_floors"]:
        return round(row["num_floors"] * FLOOR_M), 1
    return round(FLOORS.get(row["class"], FLOORS.get(row["subtype"], 2)) * FLOOR_M), 0


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--release", required=True)
    p.add_argument("--bbox", type=float, nargs=4, required=True, metavar=("서", "남", "동", "북"))
    p.add_argument("--out", required=True)
    a = p.parse_args()
    common = ["id", "names", "subtype", "class", "sources", "geometry", "bbox"]
    wanted = [("buildings", "building", [*common, "height", "num_floors", "is_underground"]), ("base", "water", common), ("base", "land_use", common), ("base", "land", common),
              ("divisions", "division", common)]
    with ThreadPoolExecutor(5) as pool:
        got = list(pool.map(lambda w: sorted((r for r in fetch(a.release, a.bbox, *w) if from_osm(r)), key=lambda r: r["id"]), wanted))
    buildings, water, use, land, division = got

    tall = []
    for r in buildings:
        if not r["is_underground"]:
            h, known = height(r)
            tall += [[h, known, name(r), *rings] for rings in shapes(r, 0.4)]
    wet = [rings for r in water for rings in shapes(r, 2)]
    green = [[GREEN[r["class"]], *rings] for r in land + use if r["class"] in GREEN for rings in shapes(r, 2)]
    places = {}
    for r in sorted(division, key=lambda r: r["subtype"] != "microhood"):  # 같은 이름이면 동네의 점을 쓴다
        if name(r)[-1:] in ("동", "리", "면"):
            _, _, lon, lat = struct.unpack("<BIdd" if r["geometry"][0] == 1 else ">BIdd", r["geometry"][:21])
            places.setdefault(name(r), [round(lat, 6), round(lon, 6)])

    out = {
        "source": f"Overture Maps {a.release}, © OpenStreetMap contributors, Overture Maps Foundation",
        "license": "ODbL-1.0 (https://opendatacommons.org/licenses/odbl/1-0/)",
        "bbox": a.bbox,
        "columns": {"buildings": ["높이 m", "자료에 있던 높이나 층수면 1, 어림값이면 0", "이름", "바깥 고리", "안쪽 고리..."],
                    "water": ["바깥 고리", "안쪽 고리..."], "green": ["종류", "바깥 고리", "안쪽 고리..."], "고리": "위도, 경도, 1e-6도, 앞 점과의 차이"},
        "places": places,
    }
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(out, ensure_ascii=False, indent=1)[:-2])
        for key, rows in (("buildings", tall), ("water", wet), ("green", green)):
            f.write(f',\n "{key}": [\n' + ",\n".join(json.dumps(r, ensure_ascii=False, separators=(",", ":")) for r in rows) + "\n]")
        f.write("\n}\n")
    print(f"{a.out}: 건물 {len(tall)}개(높이나 층수가 자료에 있는 것 {sum(b[1] for b in tall)}개), 물 {len(wet)}개, 녹지 {len(green)}개, 동네 {len(places)}개")


if __name__ == "__main__":
    main()
