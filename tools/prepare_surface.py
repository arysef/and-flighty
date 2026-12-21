"""Pack NASA's July Blue Marble mosaic as random-access regional map cells.

Requires djpeg (libjpeg-turbo 3.1.4), Pillow 11.3.0 with WebP 1.5, and
the eight full-resolution July JPEGs from the NASA page in THIRD_PARTY.md.
Allow about 120 MB of working memory and 500 MB of disk for the inputs.
Runs offline. Each source is decoded one latitude band at a time.
"""

import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import struct
import subprocess
from tempfile import TemporaryDirectory

from PIL import Image

PREFIX = "world.topo.bathy.200407.3x21600x21600."
SIDE = 600
ROWS = 21600 // SIDE
COLS = ROWS * 4
SOURCES = [letter + number for number in "12" for letter in "ABCD"]
DIGESTS = {
    "A1": "cda310b5a180c7a7da95a605bc3a3a3fa082ecf870e0d9ea48994813216bcb70",
    "B1": "15d8ceb55676e6b3e7fdcd72217d1edd665b5e7f7396c606e7b98c427b28558e",
    "C1": "ee8490ab1eb35d620d8d1ad8e69b3234c0b050e4eddb80e7232a2d165e475aa0",
    "D1": "47480a4e98289d830adc689c32356771a83cd55a003cdbf32db7ade2a6609b56",
    "A2": "1f0b66979774a6a5704d6e597024e80b9e1fe71ab64ca871d195763ae625ad02",
    "B2": "37ce4c49ff093781eb1da10c14876cea317dfdf4d93af44d8e0c3b394bcd86d7",
    "C2": "3237e61c6ed8eaab15d7cdf797b6de3ee5c62314aa05381478b76dabcba2660b",
    "D2": "6883c2d0141b8165e0c336a3df7535bd494d56e75b0d1bce6d25719644237ea5",
}


def blocks(source):
    with subprocess.Popen(["djpeg", "-pnm", "-rgb", str(source)], stdout=subprocess.PIPE) as job:
        data = job.stdout
        if (data.readline(), data.readline(), data.readline()) != (b"P6\n", b"21600 21600\n", b"255\n"):
            job.kill()
            raise ValueError(f"Unexpected source dimensions or colors in {source}")
        size = SIDE * SIDE * ROWS * 3
        for row in range(ROWS):
            band = data.read(size)
            if len(band) != size:
                raise ValueError(f"Truncated band {row} in {source}")
            for column in range(ROWS):
                # Address the RGB rows in the PPM directly. No resampling,
                # artificial texture or changes to the coordinate grid.
                cell = Image.frombytes("RGB", (SIDE, SIDE),
                                       memoryview(band)[column * SIDE * 3:],
                                       "raw", "RGB", 3 * 21600, 1)
                out = BytesIO()
                cell.save(out, "WEBP", method=3, quality=61)
                yield row, column, out.getvalue()
        if data.read(1) or job.wait() != 0:
            raise ValueError(f"Bad source {source}")


def pack(directory, target):
    offsets = [0] * (COLS * ROWS * 2 + 1)
    # The file index orders cells by latitude, while groups of 36 columns
    # belong to distinct source files. Stage one stream per quadrant.
    with TemporaryDirectory(dir=target.parent) as staging:
        tmp = Path(staging)
        for index, part in enumerate(SOURCES):
            src = directory / (PREFIX + part + ".jpg")
            if not src.exists():
                src = directory / (part + ".jpg")
            with src.open('rb') as f:
                sha = hashlib.sha256()
                for chunk in iter(lambda: f.read(1048576), b""):
                    sha.update(chunk)
                digest = sha.hexdigest()
            if digest != DIGESTS[part]:
                raise ValueError(f"Unexpected July 2004 source for {part} in {src}, SHA-256 {digest}")
            with (tmp / part).open("wb") as packed:
                for y, x, data in blocks(src):
                    row = (index // 4) * ROWS + y
                    col = (index % 4) * ROWS + x
                    offsets[row * COLS + col + 1] = len(data)
                    packed.write(data)
            print(part, digest, (tmp / part).stat().st_size, flush=True)
        assert min(offsets[1:]) > 0 and max(offsets) < 512_000
        print("Largest cell", max(offsets))
        with (tmp / "surface.afi").open("wb") as out:
            out.write(b"AFI1")
            out.write(struct.pack(f">{len(offsets)-1}I", *offsets[1:]))
            for quadrant in (0, 1):
                files = [(tmp / part).open("rb") for part in SOURCES[quadrant*4:quadrant*4+4]]
                try:
                    for y in range(ROWS):
                        for x, stream in enumerate(files):
                            first = (y + quadrant * ROWS) * COLS + x * ROWS + 1
                            n = sum(offsets[first:first+ROWS])
                            data = stream.read(n)
                            assert len(data) == n
                            out.write(data)
                    assert all(not f.read(1) for f in files)
                finally:
                    for f in files:
                        f.close()
            print("Map size", out.tell())
        (tmp / "surface.afi").replace(target)


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("directory", type=Path)
    args.add_argument("target", type=Path)
    opt = args.parse_args()
    pack(opt.directory, opt.target)
