#!/usr/bin/env python3
"""Pack public VRS callsign hints for Airframe. Input is the unmodified
https://vrs-standing-data.adsb.lol/routes.csv (CC0). No network required.
"""
import csv
import hashlib
import re
import struct
import sys
from collections import defaultdict
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
SUFFIXES = 10 * (1 + 36 + 36**2 + 36**3)
LETTERS = re.compile('[A-Z]{3}')
CALL = re.compile('[A-Z]{3}[0-9][A-Z0-9]{0,3}')


def airport_map():
    rows = defaultdict(set)
    for line in (ASSETS / 'airports.tsv').read_text().splitlines():
        fields = line.split('\t')
        if len(fields) >= 8 and LETTERS.fullmatch(fields[0]) and re.fullmatch('[A-Z]{4}', fields[7]):
            rows[fields[7]].add(fields[0])
    return {code: next(iter(names)) for code, names in rows.items() if len(names) == 1}


def letters(value):
    number = 0
    for c in value:
        number = 26 * number + ord(c) - ord('A')
    return number


def identifier(call):
    # The suffix is a digit, then up to three alphanumerics. Reserve 0..9
    # for one-digit suffixes so e.g. 7 and 007 have separate entries.
    index = int(call[3])
    for c in call[4:]:
        index = index * 36 + 10 + int(c, 36)
    return letters(call[:3]) * SUFFIXES + index


def pack(source, target):
    ports = airport_map()
    labels = {}
    with source.open(encoding='utf-8-sig', newline='') as fp:
        records = csv.reader(fp)
        assert next(records) == ['Callsign', 'Code', 'Number', 'AirlineCode', 'AirportCodes']
        for call, prefix, number, operator, route in records:
            if not CALL.fullmatch(call):
                continue
            stops = [ports.get(code) for code in route.split('-')]
            if (prefix != call[:3] or operator != prefix or number != call[3:] or
                    len(stops) != 2 or None in stops or stops[0] == stops[1]):
                labels[call] = None
                continue
            entry = letters(stops[0]) << 15 | letters(stops[1])
            if labels.setdefault(call, entry) != entry:
                labels[call] = None
    rows = sorted(identifier(call) << 30 | entry for call, entry in labels.items() if entry is not None)
    assert rows and rows[-1] < 2**63
    assert all(a >> 30 < b >> 30 for a, b in zip(rows, rows[1:]))
    with target.open('wb') as fp:
        fp.write(struct.pack('>4sI', b'AFR1', len(rows)))
        for row in rows:
            fp.write(struct.pack('>Q', row))
    print('input', hashlib.sha256(source.read_bytes()).hexdigest())
    print('routes', len(rows), 'bytes', target.stat().st_size, 'sha256', hashlib.sha256(target.read_bytes()).hexdigest())


if __name__ == '__main__':
    pack(Path(sys.argv[1]), Path(sys.argv[2]) if len(sys.argv) > 2 else ASSETS / 'routes.afr')
