#!/usr/bin/env python3
"""Detect a sudden portrait jump during the pan in realTimeFriends.

Use a 9:19.5 portrait recording at normal speed and a time interval with
one visible lavender sample marker near SFO. Decode original frames and
report the displacement in pixels normalized to a 360-pixel viewport.
This check concerns the fixture, not the position of a real traveler.
"""

import argparse
import math
import os
import subprocess
import sys
from pathlib import Path

import numpy as np


def points(path, start, stop):
    command = [
        os.environ.get("FFMPEG", "ffmpeg"), "-loglevel", "error", "-ss", str(start),
        "-i", str(path), "-an", "-t", str(stop - start),
        "-vf", "scale=360:780,crop=140:208:0:84", "-fps_mode", "passthrough",
        "-enc_time_base", "1:1000000", "-f", "rawvideo", "-pix_fmt", "rgb24", "-",
    ]
    raw = subprocess.check_output(command)
    for frame in np.frombuffer(raw, dtype=np.uint8).reshape(-1, 208, 140, 3):
        r, g, b = frame.astype(np.int16).transpose(2, 0, 1)
        y, x = np.nonzero((b > 206) & (b-r > 49) & (b-r < 139) & (r-g > 9) & (r-g < 58))
        if len(x) < 170:
            yield None
            continue
        # Ignore outlying purple tones on the water and land.
        roi = (abs(x-np.median(x)) <= 17) & (abs(y-np.median(y)) <= 17)
        if roi.sum() < 170:
            yield None
        else:
            yield float(np.mean(x[roi])), float(np.mean(y[roi]))+84


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("movie", type=Path)
    p.add_argument("start", type=float)
    p.add_argument("stop", type=float)
    args = p.parse_args()
    samples = list(points(args.movie, args.start, args.stop))
    steps = [(math.dist(a, b), i) for i, (a, b) in enumerate(zip(samples, samples[1:]), 1)
             if a is not None and b is not None]
    loss = samples.count(None)
    distance, index = max(steps, default=(0., 0))
    print(f"{len(samples)} frames, {loss} missing, maximum step {distance:.2f} px at frame {index}")
    if samples:
        print("Pan endpoints", samples[0], samples[-1])
    if not steps or loss or distance > 18 or not samples[0] or not samples[-1]:
        return 1
    return 0 if abs(samples[-1][0]-samples[0][0]) > 15 else 1


if __name__ == "__main__":
    sys.exit(main())
