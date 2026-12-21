"""Create small square Passport flags from flag-icons 7.9.0 (MIT).

Download https://registry.npmjs.org/flag-icons/-/flag-icons-7.9.0.tgz.
Run python tools/prepare_flags.py <tarball> with resvg-py 0.3.2 and
Pillow 11.3.0. Input files are read by name without unpacking the tar.
"""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
import sys
import tarfile

from PIL import Image
from resvg_py import svg_to_bytes


def main(source):
    expected = "90b9fda577b800e9b1cf78e7fe18e7dd6e4fe6dff6e22ea37a4535e0d48a3acb"
    if sha256(source.read_bytes()).hexdigest() != expected:
        raise ValueError("Expected the flag-icons 7.9.0 release tarball")
    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets"
    target = assets / "flags"
    target.mkdir(exist_ok=True)
    files = []
    with tarfile.open(source, "r:gz") as archive:
        (assets / "flag-icons.LICENSE").write_bytes(archive.extractfile("package/LICENSE").read())
        for name in sorted(archive.getnames()):
            match = re.fullmatch(r"package/flags/1x1/([a-z]{2})\.svg", name)
            if not match or match[1] == "xx":
                continue
            data = archive.extractfile(name).read().decode()
            png = svg_to_bytes(svg_string=data, width=240, height=240, skip_system_fonts=True)
            with Image.open(BytesIO(png)) as drawing:
                frame = drawing.convert("RGBA").resize((120, 120), Image.Resampling.LANCZOS)
                path = target / (match[1] + ".webp")
                frame.save(path, lossless=True, method=6)
                files.append(path)
    print(len(files), "flags", sum(p.stat().st_size for p in files), "bytes")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
