#!/usr/bin/env python3
"""Prepare a compact, offline runway layer from the two OurAirports public-domain CSV files."""
import csv
import math
from pathlib import Path
import re
import sys

assets = Path(__file__).resolve().parents[1] / "app" / "src" / "main" / "assets"
source = Path(sys.argv[1])
ports = {}
for row in (assets / "airports.tsv").read_text(encoding="utf-8").splitlines():
    code, city, name, country, lat, lon, zone, *rest = row.split("\t")
    ports[code] = float(lat), float(lon)


def nearby(a, b):
    scale = math.cos(math.radians(a[0]))
    return math.hypot(a[0] - b[0], ((a[1] - b[1] + 180) % 360 - 180) * scale) < 0.16


ids = {}
with (source / "airports.csv").open(encoding="utf-8-sig") as file:
    for item in csv.DictReader(file):
        key = (item["iata_code"] or item["icao_code"] or item["gps_code"]).strip().upper()
        if key not in ports or item["type"] == "closed":
            continue
        center = float(item["latitude_deg"]), float(item["longitude_deg"])
        if nearby(ports[key], center):
            ids[item["id"]] = key

lines = set()
with (source / "runways.csv").open(encoding="utf-8-sig") as file:
    for row in csv.DictReader(file):
        key = ids.get(row["airport_ref"])
        if not key or row["closed"] != "0":
            continue
        try:
            p1, p2 = [(float(row[side+"_latitude_deg"]), float(row[side+"_longitude_deg"])) for side in ("le", "he")]
        except (KeyError, ValueError):
            continue
        if not all(nearby(ports[key], p) for p in (p1, p2)) or p1 == p2:
            continue
        ends = [row[side+"_ident"].strip().upper() for side in ("le", "he")]
        if not all(re.fullmatch(r"(?:0?[1-9]|[1-2][0-9]|3[0-6])[LCR]?", i) for i in ends):
            continue
        length = round(float(row["length_ft"] or 0) * .3048)
        width = round(float(row["width_ft"] or 0) * .3048)
        if not 180 < length < 8200:
            continue
        coords = [str(round(coord * 100000)) for coord in (*p1, *p2)]
        lines.add("\t".join([key, *ends, *coords, str(length), str(width)]))
(assets / "runways.tsv").write_text("\n".join(sorted(lines))+"\n", encoding="ascii")
from airport_index import write_index
write_index(assets / "runways.tsv")
print(len(lines), "runways at", len({line.split("\t", 1)[0] for line in lines}), "airports")
