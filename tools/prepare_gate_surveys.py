#!/usr/bin/env python3
"""Prepare Airframe's small offline airport aerial layer from government downloads.

Use a temporary Python 3.12 environment with rasterio==1.5.2, Pillow==13.0.0
and numpy==2.5.5. Rasterio must support JP2OpenJPEG. For a fresh build:

    python tools/prepare_gate_surveys.py --cache /tmp/airfield-inputs --output /tmp/airfield-output
    python tools/prepare_gate_surveys.py --check

The 25 source hashes below pin the exact releases. Download once to the
specified cache (about 290 MB). Review a rebuilt directory before replacing
the current pack. --check only validates the packaged output and gate coverage.

BOS: MassGIS (Bureau of Geographic Information), Commonwealth of Massachusetts
EOTSS. 2025 public domain 15 cm imagery, UTM 19N. Download index COQ2025INDEX_POLY.
https://www.mass.gov/info-details/massgis-data-2025-aerial-imagery
https://www.mass.gov/info-details/massgis-frequently-asked-questions

JFK and LGA: © City of New York, NYC OTI, 2024 true orthophotos, 6 inches.
CC BY 4.0 https://creativecommons.org/licenses/by/4.0/ via NYS GIS. Filenames
and nysdop12 path come from the 2024 index layer ind24l_half_ft_4bd_nyc.
https://github.com/CityOfNewYork/nyc-geo-metadata/blob/main/Metadata/Metadata_AerialImagery.md
https://orthos.its.ny.gov/arcgis/rest/services/vector/ortho_indexes/MapServer/5

Changes: RGB selection, reprojection, cropping, JPEG encoding. Static surveys,
not evidence of current airport conditions. Gate centers are read separately
from terminals.tsv, © OpenStreetMap contributors under ODbL 1.0.
"""
import argparse
import hashlib
import math
from pathlib import Path
import re
import tempfile
import urllib.request
import zipfile

from PIL import Image

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
MASS = "https://s3.dualstack.us-east-1.amazonaws.com/download.massgis.digital.mass.gov/images/coq2025_jp2/"
NYC = "https://gisdata.ny.gov/ortho/nysdop12/new_york_city/spcs/tiles/"
LEVEL = 19
EDGE = 256
JPEG_QUALITY = 83
ARCHIVES = {
    "BOS": {
        "oq25_19TCG330905.zip": "6ad038bb555d07634aabc0abbb233a391d9c36186c94b1dc2c5e7c0d88e3bb7b",
        "oq25_19TCG330920.zip": "aef6667910097395ec502824a5c0ce918db190f7a63fcd28892813f5f451ca0c",
        "oq25_19TCG315905.zip": "b201de3778afa6ed7fd8cb7e0b3bf01d6951315984727e679a541dbfdc9f77fe",
        "oq25_19TCG315920.zip": "4c0667d9898e60a54bdf200325e7ccd13c5cf096dcc209707f8635b707036684",
    },
    "JFK": {
        "040175.zip": "4b876c54e7b9504f811a94fe72344c295ece08297625025712cd193a4a9fe719",
        "042175.zip": "fded453e195a5343fbcefde151e15528309d25a967405bfff7d803158786f93d",
        "045175.zip": "23782f39c9026683aabb6aaba048305087341dbc85998cf07c5c31698fac521c",
        "047175.zip": "15679f7917df6b0d4532d9cb00c452d78e31fd7a1f4f24f9c76c312d96f7455a",
        "040172.zip": "9f4d3d14a26f17456f2b56bfcba90d55100f00c6d914724839ab3ef8659a9648",
        "042172.zip": "47bc7324c7dc2bb0e35f6c2432be6616cde7b5b0754ed0d4b6572696709b5c76",
        "045172.zip": "b585e343958058866bbaa2d41a2f57ab5f8a637ba13883bb9b9dac35542c62d7",
        "047172.zip": "bb943ccda34ebccd5bb95f3236cc58917df5158d2a2e4a7832a5189ac4336570",
        "040170.zip": "858194803fc328b14e7948729aefbb3fa5f14083311922104664b8bf1323badb",
        "042170.zip": "411835cabc24057f00fa2f1b3fb0decdd7ca8e30ecde34601b018fce4cd68d0a",
        "045170.zip": "988b5ba422b23d4b34cb2ac447613fce8648410b8bf32f7d6aa9e743de2d33fd",
        "042167.zip": "120ee47a5f29dcbf3f92b796711235d8693b1604f740c680b1e31b018d28b7e6",
        "045167.zip": "befefa71fdd66f8615834bcfad73b72ab58933909bddfd7b8f2a41e89c2737db",
    },
    "LGA": {
        "017222.zip": "4135142788d93f44b2580e0e1a58d4c373c86d4444f8cb4731598c989536f970",
        "020222.zip": "f495c12d6bc60e7e4164f39b51c14b7feda048d28f6c32864c605c9bec2a210f",
        "015220.zip": "b6fc8c3964e0059dd040defd2b3b00a40855873c144012db24a22c52bcdd3175",
        "017220.zip": "41a76ef5ab821490bad4632263a222b5092b016f30e479d0bde86f63ef0ee876",
        "020220.zip": "705111977008653a728e69313216ad6dee6da8ca4bbbea3e9136d6b2beb9edc2",
        "022220.zip": "c6129d5647020e5fb5ca18bce3169eeffecfa7a69f31870db92f7050ee687eaa",
        "020217.zip": "525561d0a3b1949ca860ae6127b31c40937784a560c3d31e676e9a341bf4c9c9",
        "022217.zip": "aeeb87ffeae5caf5ef3e42ae2d835cdb6a91e5871356859441f4a85749b68eed",
    },
}


def footprints():
    """Read the same integer microdegree offsets as PassengerMap.kt."""
    with (ASSETS / "terminals.tsv").open(encoding="utf-8") as table:
        for line in table:
            if line.split("\t", 1)[0] not in ARCHIVES:
                continue
            code, lon, lat, *groups = line.rstrip("\n").split("\t")
            centers = []
            for group in groups:
                for token in group.split("|")[2].split():
                    label, point = token.split(":")
                    dx, dy = map(int, point.split(","))
                    lng = (int(lon) + dx) * 1e-6
                    phi = math.radians((int(lat) + dy) * 1e-6)
                    if not re.fullmatch(r"[A-Z0-9]{1,9}", label) or abs(dx) > 700000 or abs(dy) > 80000:
                        raise ValueError(f"Invalid gate at {code}")
                    x = math.floor((lng + 180) / 360 * (1 << LEVEL))
                    y = math.floor((1 - math.asinh(math.tan(phi)) / math.pi) * (1 << LEVEL) / 2)
                    centers.append((x, y))
            tiles = {(i, j) for x, y in centers
                     for i in range(x - 3, x + 4) for j in range(y - 4, y + 5)}
            if not tiles or len(tiles) > 1200:
                raise ValueError(f"Recheck the {code} download area")
            yield code, (len(centers), tiles)


def sources(code, cache):
    """One request at a time. Fail closed if any archive changes."""
    for name, expected in ARCHIVES[code].items():
        saved = cache / name
        if not saved.exists():
            url = (MASS if code == "BOS" else NYC) + name
            with urllib.request.urlopen(url, timeout=90) as response:
                data = response.read(25_000_000)
            if hashlib.sha256(data).hexdigest() != expected:
                raise ValueError(f"Unexpected download for {url}")
            saved.write_bytes(data)
        elif hashlib.sha256(saved.read_bytes()).hexdigest() != expected:
            raise ValueError(f"Invalid cached archive {saved}")
        yield saved.resolve()


def prepare(code, tiles, cache, dest):
    import numpy as np
    import rasterio
    from rasterio.transform import array_bounds, from_origin
    from rasterio.warp import reproject, Resampling, transform_bounds
    from rasterio.windows import from_bounds, Window

    xs, ys = zip(*tiles)
    x0, y0 = min(xs), min(ys)
    w, h = EDGE * (max(xs) - x0 + 1), EDGE * (max(ys) - y0 + 1)
    if w * h > 120_000_000:
        raise ValueError(f"Unexpectedly large survey extent at {code}")
    limit = math.pi * 6378137
    meters = 2 * limit / (1 << LEVEL) / EDGE
    grid = from_origin(x0 * EDGE * meters - limit, limit - y0 * EDGE * meters, meters, meters)
    extent = array_bounds(h, w, grid)
    # Project the entire airport to one grid. Keep a separate coverage band so
    # genuine black shadows or dark water do not count as missing imagery.
    target = np.zeros((4, h, w), np.uint8)
    with rasterio.Env(GDAL_CACHEMAX=175 * 1024 * 1024, GDAL_NUM_THREADS="3"):
        for archive in sources(code, cache):
            with zipfile.ZipFile(archive) as z:
                member, = (n for n in z.namelist() if n.lower().endswith(".jp2"))
            with rasterio.open(f"zip://{archive}!{member}") as src:
                if src.crs.to_epsg() != (6348 if code == "BOS" else 6539):
                    raise ValueError(f"Unexpected coordinate system in {archive}")
                window = from_bounds(*transform_bounds(3857, src.crs, *extent), transform=src.transform)
                clip = Window(math.floor(window.col_off) - 3, math.floor(window.row_off) - 3,
                              math.ceil(window.width) + 7, math.ceil(window.height) + 7)
                clip = clip.intersection(Window(0, 0, src.width, src.height))
                block = src.read((1, 2, 3, 4), window=clip)
                block[3, :, :] = 255  # replace the infrared channel with coverage
                reproject(block, target, src_transform=src.window_transform(clip), src_crs=src.crs,
                          dst_crs=3857, dst_transform=grid, init_dest_nodata=False,
                          num_threads=3, resampling=Resampling.cubic)
                del block
    folder = dest / code
    folder.mkdir()
    for x, y in sorted(tiles):
        left, top = (x - x0) * EDGE, (y - y0) * EDGE
        tile = target[:, top:top + EDGE, left:left + EDGE]
        if not tile[3].all():
            raise ValueError(f"Missing survey pixels at {code} {x} {y}")
        rgb = Image.fromarray(np.moveaxis(tile[:3], 0, -1))
        rgb.save(folder / f"{x}_{y}.jpg", quality=JPEG_QUALITY, optimize=True)


def check(root, areas):
    total = 0
    for code, (n_gates, tiles) in areas.items():
        folder = root / code
        expected = {folder / f"{x}_{y}.jpg" for x, y in tiles}
        if set(folder.iterdir()) != expected:
            raise ValueError(f"Incomplete or stale survey tiles at {code}")
        for path in expected:
            with Image.open(path) as image:
                image.load()
                if image.format != "JPEG" or image.mode != "RGB" or image.size != (EDGE, EDGE):
                    raise ValueError(f"Invalid gate image {path}")
        size = sum(f.stat().st_size for f in expected)
        total += size
        print(f"{code}: {n_gates} gates, {len(tiles)} tiles, {size:,} bytes")
    print(f"Total: {total:,} bytes")


def main():
    parser = argparse.ArgumentParser(description="Rebuild or validate the offline gate surveys")
    parser.add_argument("--check", action="store_true", help="Only check existing files, offline")
    parser.add_argument("--cache", type=Path, help="Directory for verified source archives")
    parser.add_argument("--output", type=Path, default=ASSETS / "gate-surveys")
    args = parser.parse_args()
    areas = dict(footprints())
    if set(areas) != set(ARCHIVES):
        raise ValueError("Missing airport in terminals.tsv")
    if args.check:
        return check(args.output, areas)
    if not args.cache or args.output.exists():
        parser.error("Specify --cache and an unused --output path to build the surveys")
    args.cache.mkdir(parents=True, exist_ok=True)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as temp:
        staged = Path(temp) / "gate-surveys"
        staged.mkdir()
        for code, (_, tiles) in areas.items():
            prepare(code, tiles, args.cache, staged)
        check(staged, areas)
        staged.rename(args.output)


if __name__ == "__main__":
    main()
