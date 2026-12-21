#!/usr/bin/env python3
"""Look for an empty or washed-out page as the share sheet first opens.

For the portrait 9:19.5 realTimeAnnual recording, pick a window that
starts just before the long press and ends before selecting Stamp. This
test uses the sample's ultraviolet page on a white sharing surface. It
checks the pixels of each captured frame, not display refresh or timing.
Requires FFmpeg and NumPy.
"""

import argparse
import os
from pathlib import Path
import subprocess

import numpy as np


def measure(clip, start, end):
    cmd = [os.environ.get("FFMPEG", "ffmpeg"), "-loglevel", "error", "-i", str(clip),
           "-an", "-vf", f"select='between(t,{start},{end})',scale=360:780,setpts=N/(60*TB)",
           "-fps_mode", "passthrough", "-pix_fmt", "gray", "-f", "rawvideo", "-"]
    raw = subprocess.check_output(cmd)
    frames = np.frombuffer(raw, np.uint8).reshape(-1, 780, 360)
    # Only count frames after both sides of the sheet reach the top fifth.
    white = (frames[:, 140:180, 11:46].mean((1, 2)) > 236) & (
        frames[:, 140:180, 314:349].mean((1, 2)) > 236)
    page = frames[white, 202:422, 121:239]
    if len(page) < 3:
        raise ValueError("Include more of the visible share sheet before changing the design.")
    level = page.mean((1, 2))
    blank = (page > 230).mean((1, 2)) > .94
    baseline = np.median(level[-min(len(page), 5):])
    # Delivery of a sharper image should leave the overall exposure unchanged.
    flash = (~blank) & (level - baseline > 25)
    print(f"{len(page)} visible frames, {blank.sum()} blank, {flash.sum()} bright, "
          f"peak above final level {max(level.max()-baseline,0):.1f} of 255")
    return not (blank.any() or flash.any()) and baseline < 118


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("clip", type=Path)
    p.add_argument("start", type=float)
    p.add_argument("end", type=float)
    args = p.parse_args()
    if not 0 <= args.start < args.end:
        p.error("Specify a positive interval in the clip")
    raise SystemExit(0 if measure(args.clip, args.start, args.end) else 1)
