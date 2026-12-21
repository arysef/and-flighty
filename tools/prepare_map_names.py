"""Build map-names.tsv from public-domain Natural Earth 1:10m vectors.

Requires pyshp 2.3.1, shapely 2.0.7, numpy 1.26.4. Download the following
archives into one directory from https://naturalearth.s3.amazonaws.com/

10m_physical/ne_10m_land.zip (5.1.1)
10m_physical/ne_10m_lakes.zip (5.0.0)
10m_physical/ne_10m_geography_marine_polys.zip (5.1.0)
10m_physical/ne_10m_geography_regions_polys.zip (5.0.0)
10m_cultural/ne_10m_admin_1_states_provinces.zip (5.1.1)

python3 tools/prepare_map_names.py INPUT_DIRECTORY app/src/main/assets/map-names.tsv
"""
from collections import Counter, defaultdict
from math import cos, radians
from pathlib import Path
import sys

import numpy as np
import shapefile
import shapely as geo
from shapely.geometry import shape


def records(directory, kind):
    with shapefile.Reader(str(directory / f"ne_10m_{kind}.zip")) as src:
        for item in src.iterShapeRecords():
            row = {k.lower(): v for k, v in item.record.as_dict().items()}
            yield row, shape(item.shape.__geo_interface__)


def surface(parts):
    polygons = geo.MultiPolygon([p for area in parts for p in geo.get_parts(area)])
    geo.prepare(polygons)
    return polygons


def anchor(area, land, lakes, kind, preferred):
    """Use a verified label point or choose room inside a broad part of the feature."""
    def valid(x, y):
        inside = geo.contains_xy(area, x, y)
        dry = geo.contains_xy(land, x, y) & ~geo.contains_xy(lakes, x, y)
        return inside & (dry if kind == "region" else ~dry)

    geo.prepare(area)
    if preferred and None not in preferred and valid(*preferred):
        return preferred
    # Prefer the widest interior, breaking ties toward the middle. Check the
    # coastline independently because regional polygons are generalized.
    left, bottom, right, top = area.bounds
    axis = np.linspace(0, 1, 29)
    x, y = np.meshgrid(left + axis*(right-left), bottom + axis*(top-bottom))
    inside = valid(x, y)
    if not inside.any():
        p = area.representative_point()
        return (p.x, p.y) if valid(p.x, p.y) else None
    distance = inside.astype(int)
    while inside.any():
        interior = np.zeros_like(inside)
        interior[1:-1, 1:-1] = (inside[1:-1, 1:-1] & inside[1:-1, :-2] &
                                inside[1:-1, 2:] & inside[:-2, 1:-1] & inside[2:, 1:-1])
        distance += interior
        inside = interior
    i = np.argmax(distance - (axis[:, None]-.5)**2 - (axis-.5)**2)
    return x.flat[i], y.flat[i]


def generate(directory):
    land = surface(area for row, area in records(directory, "land") if row["featurecla"] == "Land")
    bodies = list(records(directory, "lakes"))
    lakes = surface(area for row, area in bodies)
    out = []

    def add(kind, title, shape_, rank, minimum, preferred=None):
        title = " ".join(title.split())
        if not title or len(title) > 32:
            return
        if title.isupper():
            title = title.title()
        # Split islands and dateline crossings before computing a local span.
        area = max(geo.get_parts(shape_), key=lambda p: p.area)
        west, south, east, north = area.bounds
        width = round(111.2 * max(north-south, (east-west)*cos(radians((north+south)/2))))
        if width < minimum:
            return
        point = anchor(area, land, lakes, kind, preferred)
        if point is None:
            return
        x, y = (round(v, 5) for v in point)
        if abs(y) > 85 or not geo.contains_xy(area, x, y):
            return
        out.append((max(1, min(9, rank)), -width, kind, title, y, x))

    for row, area in records(directory, "geography_marine_polys"):
        name = row["name"] if row["featurecla"] == "ocean" else row["name_en"] or row["name"]
        add("water", name, area, row["scalerank"], 12)
    for row, area in bodies:
        name = row["name_en"] or row["name"]
        if "lake" in row["name"].lower().split():
            name = row["name"]
        add("water", name, area, row["scalerank"]+1, 28)

    units = defaultdict(list)
    for row, area in records(directory, "admin_1_states_provinces"):
        unit = row["geonunit"]
        if unit and unit != row["admin"]:
            units[row["admin"], unit].append(area)
        if row["scalerank"] > 6 or row["type_en"].lower() not in {
            "state", "province", "region", "republic", "territory", "autonomous region",
            "autonomous province", "autonomous community", "prefecture", "federal state",
        }:
            continue
        minimum = 40 if row["scalerank"] == 2 else 80
        add("region", row["name_en"] or row["name"], area, row["scalerank"], minimum,
            (row["longitude"], row["latitude"]))
    # Constituent countries and other large geographic units can consist
    # entirely of small local authorities with no separate admin-1 feature.
    count = Counter(country for country, name in units)
    for (country, name), parts in units.items():
        if count[country] >= 2 and len(parts) >= 2:
            add("region", name, geo.union_all(parts), 2, 100)
    for row, area in records(directory, "geography_regions_polys"):
        if row["featurecla"] in {"Continent", "Lake", "Dragons-be-here", "Island group"}:
            continue
        add("region", row["name_en"] or row["name"], area, row["scalerank"]+2, 60)

    # A state and its island or peninsula may have the same name.
    seen = defaultdict(list)
    for rank, size, kind, title, y, x in sorted(out):
        previous = seen[kind, title.casefold()]
        if any(111.2 * max(abs(y-lat), abs(x-lon)*cos(radians(y))) < max(width, -size)
               for lat, lon, width in previous):
            continue
        previous.append((y, x, -size))
        yield f"{kind}\t{title}\t{y:.5f}\t{x:.5f}\t{-size}\t{rank}\n"


if __name__ == "__main__":
    rows = list(generate(Path(sys.argv[1])))
    Path(sys.argv[2]).write_text("".join(rows), encoding="utf8")
    print(len(rows), "names")
