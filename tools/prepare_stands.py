#!/usr/bin/env python3
"""Build the independent parking stand layer. See THIRD_PARTY.md for input.
Only include separately reviewed references with an adjacent terminal.
"""
import json
import math
import sys
from pathlib import Path

from shapely.geometry import LineString, Point, Polygon
from shapely.ops import unary_union

OUTPUT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/stands.tsv'
# Each has a corresponding entry on the November 2026 LAX T4 directory.
# Position 44 is served by a bus. 42B is absent from that directory.
REVIEWED = {'43': 1526838611, '45': 1526838610}


def meters(p):
    return ((p['lon'] + 118.407) * 111320 * math.cos(math.radians(33.94)),
            (p['lat'] - 33.94) * 111100)


def prepare(doc):
    if doc.get('remark'):
        raise ValueError('Incomplete extract')
    items = doc['elements']
    terminal = unary_union([Polygon(list(map(meters, item['geometry'])))
                            for item in items if item['tags']['aeroway'] == 'terminal'
                            and item['tags'].get('ref') == '4'
                            and item['id'] in (1466603423, 1466603424)])
    if terminal.is_empty or not terminal.is_valid:
        raise ValueError('Review Terminal 4 geometry')
    rows = ['# OpenStreetMap contributors\tODbL 1.0\t' + doc['osm3s']['timestamp_osm_base']]
    for ref, way in REVIEWED.items():
        matches = [obj for obj in items if obj['tags']['aeroway'] == 'parking_position'
                   and obj['tags'].get('ref') == ref]
        if len(matches) != 1 or matches[0]['id'] != way or matches[0]['type'] != 'way':
            raise ValueError('Review aircraft stand ' + ref)
        geom = matches[0]['geometry']
        if len(geom) != 2:
            raise ValueError('Stand geometry changed')
        # Store the terminal end first regardless of digitization direction.
        p, q = sorted(geom, key=lambda point: terminal.distance(Point(meters(point))))
        a, b = meters(p), meters(q)
        if not (3 < terminal.distance(Point(a)) < 25 and 42 < terminal.distance(Point(b)) < 105
                and 40 < LineString([a, b]).length < 100):
            raise ValueError('Review aircraft stand location ' + ref)
        rows.append('\t'.join(['LAX', '4', ref, str(way)] +
                              [str(round(v * 1e6)) for o in (p, q) for v in (o['lat'], o['lon'])]))
    return '\n'.join(rows) + '\n'


if __name__ == '__main__':
    OUTPUT.write_text(prepare(json.loads(Path(sys.argv[1]).read_text('utf-8'))), 'utf-8')
