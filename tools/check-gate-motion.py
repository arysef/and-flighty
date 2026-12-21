#!/usr/bin/env python3
"""Check the JFK approach in the dark portrait gate recording.

The USGS coastal export can have bright rectangular no-data blocks. Count
coherent near-white RGB areas in the center and lower part of the map. This
is a regression check for one known view and color treatment, not an
assessment of airport accuracy, photo resolution or animation smoothness.
"""
import argparse
import os
import subprocess
from pathlib import Path

WIDTH = 144
HEIGHT = 78


def largest_square(rgb):
    # Downsample first, then look for a square of solid pale pixels. Small
    # white labels, runway stripes and route icons should remain visible.
    prev = [0] * (WIDTH + 1)
    best = 0
    for y in range(HEIGHT):
        row = [0]
        for x in range(WIDTH):
            i = 3 * (y * WIDTH + x)
            r, g, b = rgb[i:i+3]
            size = 0
            if min(r, g, b) >= 190 and max(r, g, b) - min(r, g, b) < 21:
                size = min(row[-1], prev[x], prev[x + 1]) + 1
                best = max(best, size)
            row.append(size)
        prev = row
    return best


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('clip', type=Path)
    p.add_argument('start', type=float)
    p.add_argument('end', type=float)
    args = p.parse_args()
    if not 0 <= args.start < args.end:
        p.error('Expected an increasing interval in seconds')
    roi = f"scale=180:390,crop={WIDTH}:{HEIGHT}:14:58"
    cmd = [os.environ.get('FFMPEG', 'ffmpeg'), '-loglevel', 'error', '-i', str(args.clip), '-an',
           '-vf', f"select='between(t,{args.start},{args.end})',{roi},setpts=N/(60*TB)",
           '-fps_mode', 'passthrough', '-f', 'rawvideo', '-pix_fmt', 'rgb24', 'pipe:1']
    values = []
    with subprocess.Popen(cmd, stdout=subprocess.PIPE) as decoder:
        stride = 3 * WIDTH * HEIGHT
        while True:
            rgb = decoder.stdout.read(stride)
            if not rgb:
                break
            if len(rgb) != stride:
                raise RuntimeError('Short video frame')
            values.append(largest_square(rgb))
    if decoder.returncode or len(values) < 12:
        raise SystemExit('Too few decoded frames')
    bad = [i for i, size in enumerate(values) if size >= 8]
    print(f'{len(values)} frames, largest bright square {max(values)} px, {len(bad)} suspect')
    if bad:
        raise SystemExit(f'Check interval-relative frame indices {bad[:20]}')


if __name__ == '__main__':
    main()
