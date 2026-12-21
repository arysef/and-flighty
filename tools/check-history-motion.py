#!/usr/bin/env python3
"""Check the optimized dark Passport recording with the light AOSP keyboard.

The normal accessibility tree can still report a matching flight underneath a
full-window keyboard. Verify the actual pixels while typing, then verify that
closing the sheet brings back the same part of the sample Passport. These
checks are specific to realPastFlightSearch on the 1080 x 2340 AVD. They do
not identify text or test every Android keyboard.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess

import numpy as np


def check(clip, keyboard, match, filters, before, after):
    if not 0 <= before < keyboard < match < filters < after:
        raise ValueError("Expected an opening, keyboard, match, filters and return")
    fps = 60
    run = subprocess.run([os.environ.get("FFMPEG", "ffmpeg"), "-v", "error", "-nostdin",
                          "-threads", "1", "-i", str(clip), "-an", "-vf",
                          f"fps={fps},scale=180:390,format=gray", "-f", "rawvideo", "-"],
                         check=True, capture_output=True)
    frames = np.frombuffer(run.stdout, np.uint8).reshape(-1, 390, 180)
    start, typed, end = [round(t*fps) for t in (keyboard, match, filters)]
    if round(after*fps) >= len(frames) or typed-start < 6 or end-typed < 24:
        raise ValueError("Include the keyboard, one settled match and the returned page")
    opened = frames[start:end]
    # The lower area should be occupied by the light keyboard. The query
    # and first flight above it should show light type on a dark background.
    keys = opened[:, 274:352, 12:162].mean((1, 2))
    query = (opened[:, 31:50, 40:85] > 145).mean((1, 2))
    flight = (opened[:, 87:138, 12:164] > 145).mean((1, 2))
    covered = (keys < 160) | (query > .25) | (flight < .012) | (flight > .18)
    if covered.any():
        first = (start + int(np.flatnonzero(covered)[0])) / fps
        raise ValueError(f"Missing keyboard or obscured query or match at {first:.3f}s")
    extra = (frames[typed:end, 141:211, 10:134] > 145).mean((1, 2))
    if np.min(query[typed-start:]) < .035 or np.max(extra) > .005:
        raise ValueError("Expected the entered number and only one visible result")
    left, right = frames[[round(before*fps), round(after*fps)], 30:320, 12:168].astype(np.int16)
    difference = np.abs(left-right).mean()
    if difference > 2.0:
        raise ValueError(f"Passport moved or the overlay remained visible ({difference:.2f})")
    return dict(keyboard_samples=len(keys), single_match_samples=len(extra),
                covered=int(covered.sum()), return_difference=round(float(difference), 3))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("clip", type=Path)
    parser.add_argument("--keyboard", type=float, default=2.55)
    parser.add_argument("--match", type=float, default=3.25)
    parser.add_argument("--filters", type=float, default=4.12)
    parser.add_argument("--before", type=float, default=1.4)
    parser.add_argument("--after", type=float, default=7.96)
    print(json.dumps(check(**vars(parser.parse_args())), indent=2))


if __name__ == "__main__":
    main()
