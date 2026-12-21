"""Prepare a standalone OpenStreetMap passenger layer for offline use.

Read saved Overpass JSON files. No network access is used by this script or
by the app to read these maps. Install shapely==2.0.7 and numpy==1.26.4.
This database is under ODbL 1.0. See THIRD_PARTY.md for sources and terms.
"""
import json
import math
import re
import sys
from collections import defaultdict, Counter
from pathlib import Path

from shapely.geometry import Point, Polygon, LineString
from shapely.ops import polygonize, unary_union
from shapely.strtree import STRtree

ASSETS = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
REACH = 5900
EARTH = 6371008.8
RAD = math.pi / 180


def load(raw, kind):
    data = json.loads(Path(raw).read_text('utf-8'))
    if 'remark' in data:
        raise RuntimeError(data['remark'])
    items = data['elements']
    if len(items) < 500 or not all(r['tags']['aeroway'] == kind for r in items):
        raise ValueError('Missing or unexpected airport features in ' + raw)
    return data['osm3s']['timestamp_osm_base'], items


def xy(lon, lat, origin):
    lng, phi = origin
    return (((lon - lng + 180) % 360 - 180) * math.cos(phi * RAD) * RAD * EARTH,
            (lat - phi) * RAD * EARTH)


class Directory:
    """Local spatial buckets keep the build independent of any lookup service."""
    def __init__(self):
        self.cells = defaultdict(list)
        self.origins = {}
        for row in (ASSETS / 'airports.tsv').read_text('utf-8').splitlines():
            cols = row.split('\t')
            if not cols[4] or not cols[5]:
                continue
            lon, lat = float(cols[5]), float(cols[4])
            if abs(lat) > 84 or abs(lon) > 180:
                continue
            self.cells[math.floor(lon), math.floor(lat)].append(cols[0])
            self.origins[cols[0]] = (lon, lat)

    def airport(self, lon, lat):
        candidates = []
        for ix in range(math.floor(lon)-1, math.floor(lon)+2):
            for iy in range(math.floor(lat)-1, math.floor(lat)+2):
                for code in self.cells[(ix+180) % 360 - 180, iy]:
                    d = math.hypot(*xy(lon, lat, self.origins[code]))
                    if d < REACH + 950:
                        candidates.append((d, code))
        candidates.sort()
        if not candidates or candidates[0][0] > REACH:
            return None
        if len(candidates) >= 2 and candidates[1][0] < candidates[0][0] + 950:
            return None
        return candidates[0][1]


def available(tags):
    if tags.get('access') in ('no', 'private', 'military'):
        return False
    return not any(tags.get(k, 'no') != 'no'
                   for k in ('disused', 'abandoned', 'proposed', 'construction', 'military'))


def gates(rows, directory):
    by_code = defaultdict(list)
    for r in rows:
        if r['type'] != 'node' or not available(r['tags']):
            continue
        label = r['tags']['ref'].strip().upper()
        if not re.fullmatch(r'[A-Z]{0,3}\d{1,4}[A-Z]{0,2}|[A-Z]{1,2}', label):
            continue
        code = directory.airport(r['lon'], r['lat'])
        if code:
            point = Point(*xy(r['lon'], r['lat'], directory.origins[code]))
            by_code[code].append((label, point))
    return by_code


def terminal_name(tags):
    text = ' '.join((tags.get('name:en') or tags.get('name') or '').split())
    ref = tags.get('ref', '').strip().upper()
    if re.search(r'\b(cargo|executive|general aviation|private|freight|freighter)\b', text, re.I):
        return ''
    if re.fullmatch(r'T?\d{1,2}[A-Z]?|[A-Z]', ref) and not re.search('concourse|pier', text, re.I):
        return 'Terminal ' + (ref[1:] if re.fullmatch(r'T\d+[A-Z]?', ref) else ref)
    match = re.search(r'(?:^| )terminal +([0-9]{1,2}[a-z]?|[A-Z])$', text, re.I)
    if match and not re.search(r'\b(new|old|future|temporary)\b', text, re.I):
        return 'Terminal ' + match[1].upper()
    if re.fullmatch(r'T\d{1,2}[A-Z]?', text):
        return 'Terminal ' + text[1:]
    # Keep useful concourse names without treating them as a terminal ID.
    if re.fullmatch(r'(?:concourse|pier|boarding area|satellite) [A-Z0-9]{1,3}', text, re.I):
        return text
    return ''


def shapes(rows, directory):
    # Closed outer rings only. A relation's name takes precedence over the
    # separate outlines of its members. Never infer a building from gate dots.
    grouped = defaultdict(lambda: defaultdict(list))
    used = set()
    for row in sorted(rows, key=lambda r: (r['type'] != 'relation', r['id'])):
        if not available(row['tags']):
            continue
        if row['type'] == 'relation':
            parts = [m for m in row['members'] if m['type'] == 'way' and m['role'] in ('outer', '')]
        elif row['type'] == 'way' and row['id'] not in used:
            parts = [row]
        else:
            continue
        segments = [[(p['lon'], p['lat']) for p in part.get('geometry', []) if p]
                    for part in parts]
        segments = [pts for pts in segments if len(pts) >= 2]
        if not segments:
            continue
        code = directory.airport(*segments[0][0])
        if not code:
            continue
        label = terminal_name(row['tags'])
        lines = [LineString([xy(*p, directory.origins[code]) for p in pts]) for pts in segments]
        accepted = False
        for poly in polygonize(lines):
            if not poly.is_valid or not 70 < poly.area < 1_750_000:
                continue
            if max(abs(n) for n in poly.bounds) > REACH + 400:
                continue
            grouped[code][label].append(Polygon(poly.exterior))
            accepted = True
        if accepted and row['type'] == 'relation':
            used.update(m['ref'] for m in parts)
    return grouped


def join(shaped, points):
    outlines = {}
    for label, polygons in shaped.items():
        merged = unary_union(polygons)
        parts = [merged] if merged.geom_type == 'Polygon' else list(merged.geoms)
        outlines[label] = [p.simplify(.95) for p in parts if p.geom_type == 'Polygon']
    features = [(name, polygon) for name, parts in outlines.items() for polygon in parts]
    tree = STRtree([p for _, p in features])
    assignments = defaultdict(list)
    for label, point in points:
        # Nearby gates are not evidence of a terminal. Use the actual building
        # edge with a small allowance for exits drawn just beyond the wall.
        matches = {features[idx][0] for idx in tree.query(point, predicate='dwithin', distance=9)}
        terminal = next(iter(matches)) if len(matches) == 1 else ''
        assignments[terminal].append((label, point))
    return outlines, assignments


def encode(code, origin, footprints, positions):
    lng, lat = origin
    scale = math.cos(lat * RAD)
    def pair(x, y):
        return f'{round(1e6*x/(RAD*EARTH*scale))},{round(1e6*y/(RAD*EARTH))}'
    output = [code, str(round(lng*1e6)), str(round(lat*1e6))]
    for name in sorted(set(footprints) | set(positions)):
        rings = []
        for shape in footprints.get(name, []):
            coords = [pair(x, y) for x, y in shape.exterior.coords[:-1]]
            if len(set(coords)) >= 3:
                rings.append(' '.join(coords))
        gates = [ref + ':' + pair(p.x, p.y) for ref, p in positions.get(name, [])]
        if rings or gates:
            output.append('|'.join([name, '/'.join(sorted(rings)), ' '.join(sorted(gates))]))
    return '\t'.join(output)


def main(node_file, terminal_file):
    node_stamp, rows = load(node_file, 'gate')
    terminal_stamp, buildings = load(terminal_file, 'terminal')
    directory = Directory()
    points = gates(rows, directory)
    geometry = shapes(buildings, directory)
    out = [f'# OpenStreetMap contributors\tODbL 1.0\t{node_stamp}\t{terminal_stamp}']
    stats = Counter()
    for code in sorted(set(points) | set(geometry)):
        rings, labels = join(geometry[code], points[code])
        line = encode(code, directory.origins[code], rings, labels)
        if line.count('\t') < 3:
            continue
        out.append(line)
        stats.update(airports=1, with_outlines=int(bool(rings)), with_gates=int(bool(labels)),
                     gate_points=len(points[code]), named_terminal_gates=sum(len(v) for k,v in labels.items() if k))
    path = ASSETS / 'terminals.tsv'
    path.write_text('\n'.join(out)+'\n', encoding='utf-8')
    from airport_index import write_index
    write_index(path)
    print(dict(stats), path.stat().st_size, 'bytes')


if __name__ == '__main__':
    if len(sys.argv) != 3:
        raise SystemExit('Supply gates.json and terminals.json as documented in THIRD_PARTY.md')
    main(sys.argv[1], sys.argv[2])
