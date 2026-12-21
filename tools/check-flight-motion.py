#!/usr/bin/env python3
"""Check a portrait recording for an empty screen behind Remove.

Use the interval starting with the visible confirmation and ending after
the destination settles. Works with the signed phone and realTimePreviewRemoval
emulator journeys in either theme. Require the dialog, its exit and the list to
be present in the video. Requires FFmpeg and NumPy. No network access.
"""
import argparse
import os
from pathlib import Path
import re
import subprocess

import numpy as np


def check(path, start, end):
    # Use actual presentation times. The recorder may skip unchanged frames.
    filt = f"select='between(t,{start},{end})',scale=180:390,format=gray,showinfo"
    run = subprocess.run([os.environ.get("FFMPEG", "ffmpeg"), "-hide_banner",
                          "-i", str(path), "-an", "-vf", filt,
                          "-fps_mode", "passthrough", "-pix_fmt", "gray",
                          "-f", "rawvideo", "-"], capture_output=True, check=True)
    pts = np.array([float(t) for t in re.findall(rb"pts_time:([.0-9]+)", run.stderr)])
    frames = np.frombuffer(run.stdout, np.uint8).reshape(-1, 390, 180)
    if len(frames) < 6 or len(frames) != len(pts):
        raise ValueError("Include at least six recorded frames across the transition.")
    # Crop system bars, exclude the dialog in the center, and sample
    # both the map and the departing trip/list, even under the scrim.
    bands = np.concatenate((frames[:, 30:111, 8:172], frames[:, 277:345, 8:172]), axis=1)
    deviation = bands.std((1, 2))
    flat = deviation < 3.0
    print(f"{len(pts)} recorded frames, {flat.sum()} empty, "
          f"minimum background deviation {deviation.min():.1f}/255")
    if flat.any():
        print("Empty frames at " + ", ".join(f"{t:.3f}" for t in pts[flat]) + " s")
    return not flat.any()


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("clip", type=Path)
    ap.add_argument("start", type=float)
    ap.add_argument("end", type=float)
    args = ap.parse_args()
    if not 0 <= args.start < args.end:
        ap.error("Choose an increasing time interval.")
    raise SystemExit(0 if check(args.clip, args.start, args.end) else 1)
