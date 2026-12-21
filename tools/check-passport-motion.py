#!/usr/bin/env python3
"""Look for a mixed-year Passport frame during the realTimePassport test.

Provide a 9:19.5 portrait screen recording, then three seconds values at
which the all-time, most recent and prior-year reports are settled. The
fourth value ends the interval after returning to all-time but before the
globe opens. Requires numpy and FFmpeg. These checks concern the sample
report layout only. FrameTimeline measures presentation timing separately.
"""

import argparse
import os
from pathlib import Path
import subprocess

import numpy as np


def frames(clip, start, end):
    ffmpeg = os.environ.get("FFMPEG", "ffmpeg")
    command = [ffmpeg, "-loglevel", "error", "-i", str(clip), "-an", "-vf",
               f"select='between(t,{start},{end})',scale=360:780,setpts=N/(60*TB)",
               "-fps_mode", "passthrough", "-pix_fmt", "gray", "-f", "rawvideo", "-"]
    raw = subprocess.check_output(command)
    if not raw:
        raise ValueError("No report frames in the specified interval")
    return np.frombuffer(raw, np.uint8).reshape(-1, 780, 360)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("clip", type=Path)
    parser.add_argument("all", type=float)
    parser.add_argument("recent", type=float)
    parser.add_argument("previous", type=float)
    parser.add_argument("end", type=float)
    args = parser.parse_args()
    if not 0 <= args.all < args.recent < args.previous < args.end:
        parser.error("Expected increasing timestamps in seconds")
    run = frames(args.clip, args.all, args.end)
    refs = [run[0]]
    for t in (args.recent, args.previous):
        refs.append(frames(args.clip, t, args.end)[0])
    areas = {"map": (154, 341), "flags": (348, 418), "numbers": (506, 659)}
    states = {}
    for name, (start, end) in areas.items():
        reference = np.stack([s[start:end] for s in refs]).astype(np.float32)
        differences = np.mean((reference[:, None] - reference[None]) ** 2, axis=(2, 3))
        if np.min(differences[np.triu_indices(3, 1)]) < 2:
            raise SystemExit(f"Reference views are indistinguishable for {name}")
        # Compare each original frame separately. Static periods in a variable
        # frame rate video carry no invented in-between frames.
        states[name] = [
            int(np.argmin(np.mean((row[start:end] - reference) ** 2, axis=(1, 2))))
            for row in run
        ]
    steps = []
    mismatches = []
    for i, values in enumerate(zip(*states.values())):
        if len(set(values)) > 1:
            mismatches.append((i, values))
        if not steps or steps[-1] != values[-1]:
            steps.append(values[-1])
    print(f"{len(run)} decoded report frames, transitions {steps}, {len(mismatches)} mixed")
    if mismatches:
        first, values = mismatches[0]
        raise SystemExit(f"Inspect interval frame {first}, {dict(zip(states, values))}")
    if steps != [0, 1, 2, 0]:
        raise SystemExit("Expected all-time, latest, previous, all-time")


if __name__ == "__main__":
    main()
