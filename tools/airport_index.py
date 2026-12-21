"""Write compact, sorted file offsets for read-only airport tables."""
from pathlib import Path
import struct


def write_index(table):
    data = Path(table).read_bytes()
    entries = {}
    header = b''
    offset = 0
    for line in data.splitlines(keepends=True):
        if line.startswith(b'#') and not offset:
            header = line.rstrip(b'\n')
        else:
            code = line.partition(b'\t')[0]
            assert 3 <= len(code) <= 4 and code.isalnum()
            entries.setdefault(code, offset)
        offset += len(line)
    keys = sorted(entries)
    assert list(entries) == keys and offset == len(data)
    raw = b''.join(struct.pack('>4sI', key, entries[key]) for key in keys)
    target = Path(table).with_suffix('.idx')
    target.write_bytes(struct.pack('>4sHH', b'AIR1', len(header), len(keys)) + header +
                       raw + struct.pack('>I', len(data)))
    print(target.name, len(keys), 'airports,', target.stat().st_size, 'bytes')


if __name__ == '__main__':
    assets = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
    for name in ('terminals.tsv', 'runways.tsv'):
        write_index(assets / name)
