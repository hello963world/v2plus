#!/usr/bin/env python3
"""Generate app/src/main/assets/world_map.bin from Natural Earth data.

Source (public domain, https://www.naturalearthdata.com/about/terms-of-use/):
  ne_110m_admin_0_countries.geojson from the natural-earth-vector repo
  (https://github.com/nvkelso/natural-earth-vector), plus the Bahrain
  and Singapore polygons from ne_50m_admin_0_countries.geojson (both
  countries are absent from the 110m layer; NE only carries them as
  points in its 110m tiny-countries layer). Download both, then:

    python3 script/gen_world_map.py ne_110m_admin_0_countries.geojson \
        ne_50m_admin_0_countries.geojson app/src/main/assets/world_map.bin

Pipeline: drop Antarctica, Douglas-Peucker simplify every ring
(tolerance 0.15 degrees; 0.02 for the two 50m micro polygons), drop micro-island polygons below 0.10 deg^2
bbox area (each country's largest polygon is always kept), quantize
coordinates to centidegrees (int16) and pack the binary format decoded
by com.hamkar.v2plus.ui.WorldMapData:

  char[4] 'WMAP', u8 version=1, u8 reserved
  u16 countryCount
  per country: char[3] isoA3, char[2] isoA2 ('--' if none), u16 polyCount
    per polygon: u16 ringCount
      per ring: u16 pointCount, pointCount * (i16 lonCenti, i16 latCenti)
      (ring closing point is NOT repeated; decoders wrap)

The script also verifies the capital-city anchor table that ships in
WorldMapData.kt (CAPITALS below mirrors it): every anchor must fall
inside its own country's simplified polygon; misses are reported with
their distance to the polygon so tolerances stay honest.
"""
import json
import math
import struct
import sys

TOLERANCE_DEG = 0.15
MICRO_TOLERANCE_DEG = 0.02
MICRO_FROM_50M = {"BHR", "SGP"}  # absent as polygons from the 110m layer
MIN_POLY_BBOX_AREA = 0.10   # deg^2, exterior ring bbox
MIN_HOLE_BBOX_AREA = 0.05   # deg^2
LAT_FLOOR = -60.0           # nothing south of this is kept (no Antarctica)

# ISO A2 -> (capital name, lat, lon). Mirrors WorldMapData.ANCHORS.
CAPITALS = {
    "IR": ("Tehran", 35.69, 51.39), "DE": ("Berlin", 52.52, 13.40),
    "FR": ("Paris", 48.85, 2.35), "GB": ("London", 51.51, -0.13),
    "US": ("Washington DC", 38.90, -77.04), "NL": ("Amsterdam", 52.37, 4.90),
    "SE": ("Stockholm", 59.33, 18.07), "BE": ("Brussels", 50.85, 4.35),
    "TR": ("Ankara", 39.93, 32.86), "UA": ("Kyiv", 50.45, 30.52),
    "KZ": ("Astana", 51.17, 71.43), "AE": ("Abu Dhabi", 24.45, 54.38),
    "FI": ("Helsinki", 60.17, 24.94), "ES": ("Madrid", 40.42, -3.70),
    "RU": ("Moscow", 55.76, 37.62), "CA": ("Ottawa", 45.42, -75.70),
    "AU": ("Canberra", -35.28, 149.13), "AT": ("Vienna", 48.21, 16.37),
    "IT": ("Rome", 41.90, 12.50), "PT": ("Lisbon", 38.72, -9.14),
    "HK": ("Hong Kong", 22.32, 114.17), "LT": ("Vilnius", 54.69, 25.28),
    "CH": ("Bern", 46.95, 7.45), "EE": ("Tallinn", 59.44, 24.75),
    "GR": ("Athens", 37.98, 23.73), "BR": ("Brasilia", -15.79, -47.88),
    "BG": ("Sofia", 42.70, 23.32), "CZ": ("Prague", 50.08, 14.44),
    "DK": ("Copenhagen", 55.68, 12.57), "HU": ("Budapest", 47.50, 19.04),
    "IE": ("Dublin", 53.35, -6.26), "JP": ("Tokyo", 35.68, 139.69),
    "NO": ("Oslo", 59.91, 10.75), "RO": ("Bucharest", 44.43, 26.10),
    "RS": ("Belgrade", 44.82, 20.46), "SG": ("Singapore", 1.35, 103.82),
    "PL": ("Warsaw", 52.23, 21.01), "LV": ("Riga", 56.95, 24.11),
    "AM": ("Yerevan", 40.19, 44.51), "AR": ("Buenos Aires", -34.60, -58.38),
    "AZ": ("Baku", 40.41, 49.87), "BD": ("Dhaka", 23.81, 90.41),
    "BH": ("Manama", 26.23, 50.59), "CN": ("Beijing", 39.90, 116.40),
    "CO": ("Bogota", 4.71, -74.07), "CY": ("Nicosia", 35.19, 33.38),
    "EG": ("Cairo", 30.04, 31.24), "HR": ("Zagreb", 45.81, 15.98),
    "ID": ("Jakarta", -6.21, 106.85), "IN": ("New Delhi", 28.61, 77.21),
    "IS": ("Reykjavik", 64.15, -21.94), "KR": ("Seoul", 37.57, 126.98),
    "LU": ("Luxembourg", 49.61, 6.13), "MD": ("Chisinau", 47.01, 28.86),
    "MX": ("Mexico City", 19.43, -99.13), "MY": ("Kuala Lumpur", 3.14, 101.69),
    "NZ": ("Wellington", -41.29, 174.78), "PE": ("Lima", -12.05, -77.04),
    "PH": ("Manila", 14.60, 120.98), "PK": ("Islamabad", 33.69, 73.04),
    "QA": ("Doha", 25.29, 51.53), "SA": ("Riyadh", 24.71, 46.68),
    "SK": ("Bratislava", 48.15, 17.11), "TH": ("Bangkok", 13.76, 100.50),
    "VN": ("Hanoi", 21.03, 105.85), "ZA": ("Pretoria", -25.75, 28.19),
}

# Extra projection-test cities from the task (not marker anchors).
TEST_CITIES = {
    "Sydney": ("AU", -33.87, 151.21), "New York": ("US", 40.71, -74.01),
}


def dp(points, tol):
    """Douglas-Peucker on an open polyline of (lon, lat) points."""
    if len(points) <= 2:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        ax, ay = points[a]
        bx, by = points[b]
        dx, dy = bx - ax, by - ay
        seg_len = math.hypot(dx, dy)
        worst, worst_i = tol, -1
        for i in range(a + 1, b):
            px, py = points[i]
            if seg_len == 0:
                dist = math.hypot(px - ax, py - ay)
            else:
                dist = abs((px - ax) * dy - (py - ay) * dx) / seg_len
            if dist > worst:
                worst, worst_i = dist, i
        if worst_i >= 0:
            keep[worst_i] = True
            stack.append((a, worst_i))
            stack.append((worst_i, b))
    return [p for p, k in zip(points, keep) if k]


def simplify_ring(ring, tol):
    pts = [(float(lon), float(lat)) for lon, lat in ring]
    if pts and pts[0] == pts[-1]:
        pts = pts[:-1]
    if len(pts) < 3:
        return None
    simp = dp(pts + [pts[0]], tol)[:-1]
    if len(simp) < 3:
        return None
    return simp


def bbox(ring):
    lons = [p[0] for p in ring]
    lats = [p[1] for p in ring]
    return min(lons), min(lats), max(lons), max(lats)


def bbox_area(ring):
    x0, y0, x1, y1 = bbox(ring)
    return (x1 - x0) * (y1 - y0)


def point_in_ring(lon, lat, ring):
    inside = False
    n = len(ring)
    for i in range(n):
        x1, y1 = ring[i]
        x2, y2 = ring[(i + 1) % n]
        if (y1 > lat) != (y2 > lat):
            x = x1 + (lat - y1) * (x2 - x1) / (y2 - y1)
            if lon < x:
                inside = not inside
    return inside


def point_in_country(lon, lat, polys):
    for poly in polys:
        inside = False
        for ring in poly:
            if point_in_ring(lon, lat, ring):
                inside = not inside
        if inside:
            return True
    return False


def dist_to_country(lat, lon, polys):
    """Approx distance (deg) from point to the nearest ring vertex/edge."""
    best = 1e9
    for poly in polys:
        for ring in poly:
            n = len(ring)
            for i in range(n):
                x1, y1 = ring[i]
                x2, y2 = ring[(i + 1) % n]
                dx, dy = x2 - x1, y2 - y1
                seg2 = dx * dx + dy * dy
                t = 0.0 if seg2 == 0 else max(
                    0.0, min(1.0, ((lon - x1) * dx + (lat - y1) * dy) / seg2))
                d = math.hypot(lon - (x1 + t * dx), lat - (y1 + t * dy))
                best = min(best, d)
    return best


def load_features(path):
    with open(path) as fh:
        return json.load(fh)["features"]


def main():
    src, src50, out = sys.argv[1], sys.argv[2], sys.argv[3]
    features = load_features(src)
    micro = [f for f in load_features(src50)
             if (f["properties"].get("ISO_A3_EH") in MICRO_FROM_50M)]
    features += micro
    micro_names = {f["properties"]["NAME"] for f in micro}
    pseudo = {"N. Cyprus": "CYN", "Somaliland": "SOL", "Kosovo": "KOS"}
    countries = []  # (iso3, iso2, [polygon[ring[(lon,lat)]]])
    for feat in features:
        props = feat["properties"]
        name = props["NAME"]
        if name == "Antarctica":
            continue
        iso3 = props.get("ISO_A3_EH") or "-99"
        if iso3 == "-99":
            iso3 = props.get("ISO_A3") or "-99"
        if iso3 == "-99":
            iso3 = pseudo.get(name)
        if not iso3:
            print("SKIP no code:", name)
            continue
        iso2 = props.get("ISO_A2_EH") or "--"
        if iso2 == "-99":
            iso2 = "--"
        geom = feat["geometry"]
        raw_polys = (geom["coordinates"] if geom["type"] == "MultiPolygon"
                     else [geom["coordinates"]])
        polys = []
        for raw_poly in raw_polys:
            rings = []
            for raw_ring in raw_poly:
                if max(p[1] for p in raw_ring) < LAT_FLOOR:
                    rings = None
                    break
                simp = simplify_ring(
                    raw_ring,
                    MICRO_TOLERANCE_DEG if name in micro_names
                    else TOLERANCE_DEG)
                if simp is None:
                    if not rings:  # exterior died: drop whole polygon
                        rings = None
                    break
                rings.append(simp)
            if rings:
                polys.append(rings)
        if not polys:
            continue
        # Keep the largest polygon plus any above the micro-island floor.
        polys.sort(key=lambda p: -bbox_area(p[0]))
        kept = [polys[0]] + [p for p in polys[1:]
                             if bbox_area(p[0]) >= MIN_POLY_BBOX_AREA]
        # Drop micro holes.
        kept = [[p[0]] + [r for r in p[1:]
                          if bbox_area(r) >= MIN_HOLE_BBOX_AREA]
                for p in kept]
        countries.append((iso3, iso2, kept))

    buf = bytearray()
    buf += b"WMAP" + bytes([1, 0])
    buf += struct.pack(">H", len(countries))
    npts = 0
    for iso3, iso2, polys in countries:
        buf += iso3.encode("ascii")
        buf += (iso2 if len(iso2) == 2 else "--").encode("ascii")
        buf += struct.pack(">H", len(polys))
        for poly in polys:
            buf += struct.pack(">H", len(poly))
            for ring in poly:
                npts += len(ring)
                buf += struct.pack(">H", len(ring))
                for lon, lat in ring:
                    buf += struct.pack(">hh", int(round(lon * 100)),
                                       int(round(lat * 100)))
    with open(out, "wb") as fh:
        fh.write(buf)
    print(f"wrote {out}: {len(countries)} countries, {npts} points, "
          f"{len(buf)} bytes")

    by_a2 = {}
    by_a3 = {}
    for iso3, iso2, polys in countries:
        by_a3[iso3] = polys
        if iso2 != "--":
            by_a2[iso2] = polys
    # Hong Kong is part of China's NE feature; its anchor checks vs CHN.
    check_map = dict(by_a2)
    if "HK" not in check_map:
        check_map["HK"] = by_a3["CHN"]
    failures = 0
    for a2, (city, lat, lon) in sorted(CAPITALS.items()):
        polys = check_map.get(a2)
        if polys is None:
            print(f"ANCHOR {a2} {city}: NO POLYGON")
            failures += 1
        elif not point_in_country(lon, lat, polys):
            d = dist_to_country(lat, lon, polys)
            print(f"ANCHOR {a2} {city}: OUTSIDE by {d:.2f} deg")
            failures += 1
    for city, (a2, lat, lon) in TEST_CITIES.items():
        polys = by_a2[a2]
        ok = point_in_country(lon, lat, polys)
        print(f"CITY {city}: {'inside ' + a2 if ok else 'OUTSIDE'}")
        failures += 0 if ok else 1
    print("anchor failures:", failures)


if __name__ == "__main__":
    main()
