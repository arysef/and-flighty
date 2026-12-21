"""Generate offline labels from Natural Earth 1:50m populated places simple, public domain."""
import json
from pathlib import Path
import sys

def build(source, out):
    rows = []
    for item in json.loads(Path(source).read_text())["features"]:
        rec = item["properties"]
        name = " ".join(rec["name"].split())
        lon, lat = item["geometry"]["coordinates"][:2]
        inhabitants = int(rec.get("pop_max") or 0)
        priority = inhabitants + (500000 if rec.get("worldcity") else 0)
        rows.append((priority, f"{name}\t{lat:.5f}\t{lon:.5f}\t{inhabitants}"))
    Path(out).write_text("\n".join(line for _,line in sorted(rows, reverse=True))+"\n")

if __name__ == "__main__":
    build(*sys.argv[1:3])
