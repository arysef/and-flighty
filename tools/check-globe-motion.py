#!/usr/bin/env python3
"""Check every decoded frame in the JFK–LAX fixture's visible route interval.

Use the untrimmed portrait recording from realFlightAndAirportMaps. Supply
the part of the recording just after tapping Route and before closing the
flight. This regression measures the map area under the controls. It cannot
measure animation timing or establish that the projected route is correct.
"""
import argparse
import os
import subprocess
import sys
from pathlib import Path


def coverage(frame):
    shaded = 0
    for r, g, b in zip(frame[::3], frame[1::3], frame[2::3]):
        if 48 < r + g + b and max(r, g, b) < 223 and max(r, g, b) - min(r, g, b) > 5:
            shaded += 1
    return shaded * 300 / len(frame)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("clip", type=Path)
    parser.add_argument("start", type=float)
    parser.add_argument("end", type=float)
    args = parser.parse_args()
    if not 0 <= args.start < args.end:
        parser.error("Expected an increasing interval in seconds")
    roi_size = 114 * 70 * 3
    # Scale after selecting, with no synthetic intermediate frames.
    cmd = [os.environ.get("FFMPEG", "ffmpeg"), "-loglevel", "error", "-i", str(args.clip), "-an",
           "-vf", f"select='between(t,{args.start},{args.end})',scale=180:390,crop=114:70:30:42,setpts=N/(60*TB)",
           "-fps_mode", "passthrough", "-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1"]
    values = []
    with subprocess.Popen(cmd, stdout=subprocess.PIPE) as decoder:
        while True:
            frame = decoder.stdout.read(roi_size)
            if not frame:
                break
            if len(frame) != roi_size:
                raise RuntimeError("Short video frame")
            values.append(coverage(frame))
    if decoder.returncode or not values:
        sys.exit("No valid decoded frames")
    blank = [i for i, value in enumerate(values) if value < 24]
    print(f"{len(values)} frames, minimum shaded area {min(values):.1f}%, {len(blank)} suspect")
    if blank:
        sys.exit(f"Inspect frame {blank[0]} in the selected interval")


if __name__ == "__main__":
    main()
