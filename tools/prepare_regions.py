"""Build the on-device regional map. Needs pyshp 2.3.1, NumPy and ffmpeg.

The first argument is a directory with the following Natural Earth downloads.
Use https://naturalearth.s3.amazonaws.com/ plus the appropriate path.

10m_cultural/ne_10m_populated_places_simple.zip
10m_physical/ne_10m_rivers_lake_centerlines.zip
10m_cultural/ne_10m_roads.zip
10m_physical/ne_10m_lakes.zip
10m_raster/SR_HR.zip

Also requires https://download.geonames.org/export/dump/cities500.zip
from GeoNames under CC BY 4.0. The included release uses the 2026-12-19 dump,
SHA-256 3f832b32e414194bee9e98e9c78a592f1397e8f3dc6cb4bfd703d7cd79588e7a.

The second argument is app/src/main/assets/regions.afm. No network requests.
"""
from collections import Counter
from itertools import chain
from math import ceil, floor
import os
import re
from pathlib import Path
import shutil
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import zipfile
import zlib

import numpy as np
import shapefile

SIDE, COLS, ROWS, Q = 5, 72, 36, 5000
TERRAIN = 150
LAKE, RIVER, ROAD, HIGHWAY, TOWN = 1, 2, 3, 4, 5


def cell(x, y):
    return min(71, max(0, int((x + 180) // SIDE))), min(35, max(0, int((90 - y) // SIDE)))


def clip(points, axis, edge, direction):
    """Clip a closed lake to one grid boundary."""
    if not points:
        return []
    result = []
    last = points[-1]
    inside = (last[axis] - edge) * direction >= 0
    for here in points:
        ok = (here[axis] - edge) * direction >= 0
        if inside != ok:
            k = (edge - last[axis]) / (here[axis] - last[axis])
            result.append(tuple(a + (b - a) * k for a, b in zip(last, here)))
        if ok:
            result.append(here)
        inside, last = ok, here
    return result


def draw_lake(points, save):
    x, y = zip(*points)
    x0, y0 = cell(min(x), max(y))
    x1, y1 = cell(max(x), min(y))
    for col in range(x0, x1 + 1):
        left = col * SIDE - 180
        band = clip(clip(points, 0, left, 1), 0, left + SIDE, -1)
        for row in range(y0, y1 + 1):
            top = 90 - row * SIDE
            result = clip(clip(band, 1, top, -1), 1, top - SIDE, 1)
            if len(result) >= 3:
                save(col, row, LAKE, result)


def draw_stroke(points, kind, save, route):
    """Group neighboring segments. Each border segment belongs to both tiles."""
    active = {}
    for a, b in zip(points, points[1:]):
        if abs(a[0]-b[0]) > 180:
            for (x, y), line in active.items():
                save(x, y, kind, line, route=route)
            active = {}
            continue
        ax, ay = cell(*a)
        bx, by = cell(*b)
        cells = {(x, y) for x in range(min(ax, bx), max(ax, bx) + 1)
                 for y in range(min(ay, by), max(ay, by) + 1)}
        for x, y in set(active) - cells:
            save(x, y, kind, active.pop((x, y)), route=route)
        for key in cells:
            active.setdefault(key, [a]).append(b)
    for (x, y), line in active.items():
        save(x, y, kind, line, route=route)


def features(source):
    tiles = [bytearray() for _ in range(COLS * ROWS)]
    stats = Counter()

    def save(col, row, kind, points, town=None, route=""):
        center_x = col * SIDE - 177.5
        center_y = 87.5 - row * SIDE
        coords = []
        for x, y in points:
            now = round((x - center_x)*Q), round((y - center_y)*Q)
            if not coords or coords[-1] != now:
                coords.append(now)
        if len(coords) < (1 if town else 2):
            return
        stats[kind] += 1
        data = tiles[row*COLS+col]
        data.extend(struct.pack(">BH", kind, len(coords)))
        data.extend(struct.pack(">" + "hh"*len(coords), *chain.from_iterable(coords)))
        if kind == HIGHWAY:
            route = route.encode("ascii")
            data.extend(struct.pack("B", len(route)) + route)
        if town:
            name, size = town
            name = name.encode("utf8")
            data.extend(struct.pack(">iB", size, len(name)))
            data.extend(name)

    labels = set()

    def town(x, y, name, population):
        # Keep the larger settlement in each small cell. Prefer the populated
        # place selected for Natural Earth's multilingual global reference.
        # Keep nearby towns available when a route or aircraft hides the
        # first label. The renderer ranks the visible candidates at run time.
        cell_id = floor(x * 14), floor(y * 14)
        if cell_id in labels or not name or len(name.encode("utf8")) > 255:
            return
        labels.add(cell_id)
        save(*cell(x, y), TOWN, [(x, y)], (name, min(2**31-1, max(0, population))))

    for layer, kind in [("rivers_lake_centerlines", RIVER), ("lakes", LAKE),
                        ("roads", ROAD), ("populated_places_simple", TOWN)]:
        with shapefile.Reader(str(source / ("ne_10m_" + layer + ".zip"))) as reader:
            for entity in reader.iterShapeRecords():
                shape = entity.shape
                item = entity.record
                if not shape.points:
                    continue
                if kind == TOWN:
                    name = " ".join(item.name.split())
                    if name:
                        town(*shape.points[0], name, int(item.pop_max or 0))
                    continue
                if kind == ROAD and item.type.startswith(("Ferry", "Track")):
                    continue
                actual = HIGHWAY if kind == ROAD and item.type in ("Major Highway", "Beltway") else kind
                route = ""
                if actual == HIGHWAY:
                    # Preserve the supplied number. Unmarked major roads are
                    # not necessarily interstates or even national highways.
                    name = str(item.name or "").strip().upper()
                    if re.fullmatch(r"[A-Z]?[0-9]{1,4}[A-Z]?", name):
                        route = name
                breaks = list(shape.parts) + [len(shape.points)]
                for left, right in zip(breaks, breaks[1:]):
                    points = shape.points[left:right]
                    if len(points) < 2:
                        continue
                    if actual == LAKE:
                        draw_lake(points, save)
                    else:
                        draw_stroke(points, actual, save, route)
    print("Natural Earth features", dict(stats), flush=True)
    population = []
    with zipfile.ZipFile(source / "cities500.zip") as archive, archive.open("cities500.txt") as stream:
        for row in stream:
            fields = row.decode("utf8").strip().split("\t")
            if fields[6] != "P" or fields[7] in ("PPLX", "PPLQ", "PPLH", "PPLW"):
                continue
            name = " ".join(fields[1].split())
            population.append((int(fields[14]), name, float(fields[5]), float(fields[4])))
    for size, name, x, y in sorted(population, reverse=True):
        town(x, y, name, size)
    print("Features by layer", dict(stats), flush=True)
    return tiles


def terrain(directory, source):
    """Read the relief intensity grid as numerical samples, north to south."""
    raster = directory / "shading.tif"
    raw = directory / "shading.raw"
    with zipfile.ZipFile(source/"SR_HR.zip") as archive, archive.open("SR_HR.tif") as stream:
        with open(raster, "wb") as target:
            shutil.copyfileobj(stream, target)
    subprocess.run([os.environ.get("FFMPEG", "ffmpeg"), "-loglevel", "error",
                    "-i", str(raster), "-f", "rawvideo", "-pix_fmt", "gray", str(raw)], check=True)
    assert raw.stat().st_size == 21600 * 10800
    return np.memmap(raw, dtype=np.uint8, mode="r", shape=(10800, 21600))


def build(source, path):
    vectors = features(source)
    lengths = []
    with TemporaryDirectory() as tmp, open(path, "wb") as out:
        relief = terrain(Path(tmp), source)
        out.write(b"AFM2" + bytes(ROWS*COLS*4))
        steps = [95, 123, 146, 163, 179, 188, 195, 199, 203, 209, 213, 217, 223, 231, 240]
        for i, vector in enumerate(vectors):
            y, x = divmod(i, COLS)
            patch = relief[y*300:(y+1)*300, x*300:(x+1)*300]
            mean = patch.reshape(TERRAIN, 2, TERRAIN, 2).mean(axis=(1, 3))
            levels = np.digitize(mean, steps).astype(np.uint8).ravel()
            shade = (levels[0::2]*16 + levels[1::2]).tobytes()
            chunk = zlib.compress(shade + vector + b"\0", 7) if vector or np.any(levels!=9) else b""
            lengths.append(len(chunk))
            out.write(chunk)
        out.seek(4)
        out.write(struct.pack(">"+"I"*len(lengths), *lengths))
    print("Tiles, largest tile and total bytes", sum(bool(v) for v in lengths), max(lengths), path.stat().st_size)


if __name__ == "__main__":
    build(Path(sys.argv[1]), Path(sys.argv[2]))
