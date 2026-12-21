"""Supplement the IATA directory with cross-checked four-letter airfields.

Use airportsdata 20250909 and OurAirports' airports.csv (public domain).
Run after prepare_assets.py and before prepare_runways.py. Existing IATA
rows and aliases always win. No timezone is inferred from coordinates.
"""
from collections import defaultdict
from pathlib import Path
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
import csv
import math
import re
import sys

import airportsdata


def fields(source, base):
    known = airportsdata.load("ICAO")
    candidates = defaultdict(list)
    for row in csv.DictReader(source):
        if row["type"] not in ("small_airport", "medium_airport", "large_airport", "seaplane_base"):
            continue
        if row["iata_code"]:
            continue
        code = (row["icao_code"] or row["gps_code"]).strip().upper()
        if not re.fullmatch("[A-Z]{4}", code) or code in base or code in {"ZZZZ", "XXXX", "NONE"}:
            continue
        other = known.get(code)
        if not other or other["iata"] or row["iso_country"] != other["country"]:
            continue
        try:
            lat, lon = float(row["latitude_deg"]), float(row["longitude_deg"])
            ZoneInfo(other["tz"])
        except (ValueError, TypeError, ZoneInfoNotFoundError):
            continue
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            continue
        delta = ((lon-other["lon"] + 180) % 360 - 180) * math.cos(math.radians(lat))
        if math.hypot(lat-other["lat"], delta)*111.2 > 5:
            continue
        # A GPS designator is searchable but is not by itself proof of ICAO registration.
        name = row["name"].strip() or other["name"]
        city = row["municipality"].strip() or other["city"] or name
        candidates[code].append((code, city, name, other["country"], round(lat, 6), round(lon, 6),
                                 other["tz"], row["icao_code"]))
    return [records[0] for code, records in sorted(candidates.items()) if len(records) == 1]


def main(directory):
    target = Path(__file__).resolve().parents[1] / "app" / "src" / "main" / "assets" / "airports.tsv"
    original = [line for line in target.read_text("utf8").splitlines() if len(line.split("\t")[0]) == 3]
    base = {line.split("\t")[7] for line in original}
    with (directory / "airports.csv").open(encoding="utf-8-sig") as src:
        extra = fields(src, base)
    with target.open("w", encoding="utf8") as out:
        out.write("\n".join(original)+"\n")
        for row in extra:
            print(*(" ".join(str(i).split()) for i in row), sep="\t", file=out)
    print(len(original), "IATA entries,", len(extra), "additional,", len(original)+len(extra), "total")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
