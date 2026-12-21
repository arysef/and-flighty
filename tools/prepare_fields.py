"""Offline context for passenger maps. Not for navigation.
Run python3 tools/prepare_fields.py <empty cache directory> to download the three
FAA AIS public Airport Diagram layers, verify they are all from the same edition,
and write app/src/main/assets/fields.afd. Run on a fresh directory for updates.
Requires only Python 3.9+ and curl. Use --offline to rebuild from saved responses.
"""
from collections import Counter, defaultdict
from pathlib import Path
import argparse
import hashlib
import json
import math
import re
import struct
import subprocess
from urllib.parse import urlencode

ROOT = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
URL = 'https://services6.arcgis.com/ssFJjBXIUyZDrSYZ/ArcGIS/rest/services/AM_{}/FeatureServer/0'
TYPES = ['Apron', 'Taxiway', 'Building']


def fetch(path, url, offline, **params):
    if not path.is_file():
        if offline:
            raise FileNotFoundError(path)
        tmp = path.with_suffix('.tmp')
        subprocess.run(['curl', '--compressed', '--fail', '--silent', '--show-error',
                        '--max-time', '120', '--retry', '2', url+'?'+urlencode(params),
                        '-o', str(tmp)], check=True)
        raw = json.loads(tmp.read_bytes())
        if 'error' in raw:
            raise ValueError(raw['error'])
        tmp.replace(path)
        return raw
    return json.loads(path.read_bytes())


def retrieve(base, offline):
    cycle = None
    for group in TYPES:
        root = URL.format(group)
        info = fetch(base/(group+'.json'), root, offline, f='json')
        item = 'https://www.arcgis.com/sharing/rest/content/items/'+info['serviceItemId']
        terms = fetch(base/(group+'-catalog.json'), item, offline, f='pjson')
        if terms['owner'] != 'AeronauticalInformationServices_FAA' or 'public use' not in terms['licenseInfo']:
            raise ValueError('Check the current ArcGIS dataset owner and license.')
        edition = re.search(r'0901Z (\d+ [A-Za-z]+ \d{4}) to 0901Z (\d+ [A-Za-z]+ \d{4})',
                            ' '.join(re.sub('<[^>]+>', '', terms['description']).split()))
        if not edition or (cycle is not None and cycle != edition.groups()):
            raise ValueError('Check the effective dates for all three FAA layers.')
        cycle = edition.groups()
        count = fetch(base/(group+'-count.json'), root+'/query', offline,
                      f='json', where='1=1', returnCountOnly='true')['count']
        seen = set()
        while len(seen) < count:
            data = fetch(base/(group+'-%06d.json' % len(seen)), root+'/query', offline,
                         f='json', where='1=1', outFields='OBJECTID,FAA_ID,ICAO_ID,DESIGNATOR',
                         returnGeometry='true', outSR=4326, geometryPrecision=6, orderByFields='OBJECTID',
                         resultOffset=len(seen), resultRecordCount=min(1500, info['maxRecordCount']))
            if not data.get('features') or data['spatialReference']['wkid'] != 4326:
                raise ValueError('Missing features or coordinate system')
            for row in data['features']:
                key = row['attributes']['OBJECTID']
                if key in seen:
                    raise ValueError('Repeated OBJECTID')
                seen.add(key)
                yield cycle, group, row
        if count != len(seen):
            raise ValueError('Incomplete FAA layer')
        print(group, len(seen), cycle, flush=True)


# GPS-only entries can match an explicit FAA ICAO_ID if they also agree in
# position. Never join a local FAA_ID (which may be reassigned) to IATA.
def directory():
    ports = defaultdict(list)
    for line in (ROOT/'airports.tsv').read_text('utf8').splitlines():
        code, _, _, country, lat, lon, _, icao = line.split('\t')
        key = icao or code
        if len(key) == 4 and country in {'US', 'VI', 'PR', 'GU', 'MP', 'AS'}:
            ports[key].append((code, float(lat), float(lon)))
    return {k: v[0] for k, v in ports.items() if len(v) == 1}


def put(buf, n):
    n = -(n*2+1) if n < 0 else n*2
    while n >= 128:
        buf.append(128 | (n & 127))
        n >>= 7
    buf.append(n)


def compile_maps(base, offline):
    ports = directory()
    maps = defaultdict(lambda: [bytearray() for _ in TYPES])
    totals = Counter()
    ignored = Counter()
    cycle = None
    for cycle, group, record in retrieve(base, offline):
        key = record['attributes']['ICAO_ID']
        if key not in ports:
            ignored['unknown field'] += 1
            continue
        code, base_lat, base_lon = ports[key]
        c = math.cos(math.radians(base_lat))
        for ring in record['geometry']['rings']:
            if any(math.hypot(y-base_lat, (x-base_lon)*c) > 0.15 for x, y in ring):
                ignored['out of bounds'] += 1
                continue
            points = []
            for x, y in ring:
                point = round(x*500000), round(y*500000)
                if not points or point != points[-1]:
                    points.append(point)
            if len(points) > 1 and points[0] == points[-1]:
                points.pop()
            if len(set(points)) < 3:
                ignored['degenerate ring'] += 1
                continue
            chunk = maps[code][TYPES.index(group)]
            chunk.extend(struct.pack('>Hii', len(points), *points[0]))
            for (x0, y0), (x, y) in zip(points, points[1:]):
                put(chunk, x-x0)
                put(chunk, y-y0)
            totals[group] += 1
    if not cycle or not all(totals[t] for t in TYPES):
        raise ValueError('No airport diagrams found')
    label = ' – '.join(cycle).encode('utf8')
    table = bytearray(b'AFD1' + bytes([len(label)]) + label + struct.pack('>H', len(maps)))
    data = bytearray()
    for key, layers in sorted(maps.items()):
        table.extend(struct.pack('>4sI', key.encode('ascii'), sum(map(len, layers))+6))
        for layer in layers:
            data.extend(layer)
            data.extend(b'\0\0')
    result = table + data
    print(len(maps), 'airports, rings:', dict(totals), 'skipped:', dict(ignored))
    print(len(result), hashlib.sha256(result).hexdigest())
    print('Largest payload', max(sum(map(len, values))+6 for values in maps.values()))
    (ROOT/'fields.afd').write_bytes(result)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('cache', type=Path)
    parser.add_argument('--offline', action='store_true')
    args = parser.parse_args()
    args.cache.mkdir(exist_ok=True, parents=True)
    compile_maps(args.cache, args.offline)
