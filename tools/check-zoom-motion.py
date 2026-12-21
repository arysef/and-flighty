#!/usr/bin/env python3
"""Check the four gestures in a trimmed, portrait, 720 × 1560 comparison.

The title must remain at rest through every frame, including the interval
between touches. Track landmarks to check that each gesture moved the map.
Useful for detecting a premature transition to the expanded map. Alignment
of trimmed recordings cannot measure touch latency or display frame rate.

Use --terrain for the separate regional journey. It intentionally opens the
map once, after three zooms and a pan. Track the same landmarks on return.
Use --flight for the trimmed realFlightZoom route and airport recording.
Use --printed for the Flight Passport report from its first settled frame to Fit.
Use --places for the signed sample opening and returning from London.
Use --switch for the signed sample with touches, sheet pull and pan.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess

import cv2
import numpy as np

FPS = 60
WINDOWS = (0.82, 4.12, 7.54, 10.86)


def samples(clip):
    # A full map crop and the strip containing the My Flights title.
    command = [os.environ.get("FFMPEG", "ffmpeg"), "-v", "error", "-nostdin",
               "-threads", "1", "-filter_threads", "1", "-i", str(clip),
               "-vf", "fps=60,crop=720:700:0:130", "-an", "-pix_fmt", "gray",
               "-f", "rawvideo", "-"]
    with subprocess.Popen(command, stdout=subprocess.PIPE) as run:
        try:
            while frame := run.stdout.read(720 * 700):
                if len(frame) != 720 * 700:
                    raise ValueError("Incomplete frame")
                pixels = np.frombuffer(frame, dtype=np.uint8).reshape((700, 720))
                yield pixels[4:498, 24:586], pixels[550:646, 40:380]
        finally:
            run.stdout.close()
        if run.wait():
            raise RuntimeError("FFmpeg failed")


def moving(before, after, points):
    if np.array_equal(before, after):
        return False
    found, ok, errors = cv2.calcOpticalFlowPyrLK(before, after, points, None,
                                                winSize=(23, 23), maxLevel=2)
    valid = (ok[:, 0] > 0) & (errors[:, 0] < 15)
    shift = np.linalg.norm((found - points)[valid, 0, :], axis=1)
    return np.count_nonzero(shift > 1.4) > max(4, len(shift) // 4)


def measure(clip):
    title = None
    maximum = 0.
    worst = 0
    onsets, features = [], []
    group = 0
    frames = 0
    index = [int(t * FPS) for t in WINDOWS]
    for frame, (area, header) in enumerate(samples(clip)):
        frames += 1
        if title is None:
            title = header.copy()
            if np.count_nonzero(title > 190) < 400:
                raise ValueError("Missing initial My Flights title")
        difference = cv2.mean(cv2.absdiff(title, header))[0]
        if difference > maximum:
            maximum = difference
            worst = frame
        if group >= len(index) or frame < index[group]:
            continue
        if frame == index[group]:
            before = area.copy()
            points = cv2.goodFeaturesToTrack(before, 250, .001, 10)
            if points is None or len(points) < 6:
                raise ValueError(f"No landmarks before gesture {group + 1}")
            features.append(len(points))
            consecutive = 0
        if frame - index[group] > 45:
            raise ValueError(f"No sustained map movement on gesture {group + 1}")
        consecutive = consecutive + 1 if moving(before, area, points) else 0
        if consecutive >= 3:
            onsets.append(round((frame - 2) / FPS, 3))
            group += 1
    if len(onsets) != 4 or frames < 740:
        raise ValueError("Expected all four gestures and the final settled map")
    if maximum > 6.:
        raise ValueError(f"Title moved or disappeared at {worst / FPS:.3f}s (mean change {maximum:.2f})")
    return dict(samples=frames, movements_s=onsets, landmarks=features,
                largest_mean_title_change=round(maximum, 3))


def regional(clip):
    """Count map openings and measure drift after the full-map detour."""
    from collections import deque

    prior = deque(maxlen=36)
    title = before = after = None
    openings = []
    returned = []
    outside = False
    runs = []
    last = None
    for idx, (area, header) in enumerate(samples(clip)):
        header = header.copy()
        area = area.copy()
        if title is None:
            if np.count_nonzero(header > 190) < 400:
                raise ValueError("Expected the preview sheet before the first gesture")
            title = header
        off = cv2.mean(cv2.absdiff(title, header))[0] > 6.
        if off and not outside:
            openings.append(idx)
            if len(prior) < prior.maxlen:
                raise ValueError("Map opened before the comparison started")
            # Avoid capturing the single tap that triggered expansion.
            before = prior[0]
        elif outside and not off:
            returned.append(idx)
        outside = off
        if not off and not openings:
            # The terrain extends past this crop at the deepest magnification.
            # A touch dot by itself is too small to meet the motion threshold.
            if last is not None:
                change = cv2.absdiff(last, area)
                amount = np.count_nonzero(change > 7) / change.size
                if amount > .07:
                    if not runs or idx - runs[-1][1] > 10:
                        runs.append([idx, idx])
                    runs[-1][1] = idx
            last = area
            prior.append(area)
        if not off and returned:
            after = area

    if len(openings) != 1 or len(returned) != 1 or outside:
        raise ValueError(f"Expected one opening and one return, got {openings} / {returned}")
    if openings[0] < 8 * FPS or returned[0] - openings[0] < 6 * FPS:
        raise ValueError("Map opened prematurely or the full-screen trip was cut short")
    movements = [pair for pair in runs if pair[1] - pair[0] > 9]
    if len(movements) < 4:
        raise ValueError(f"Missing a zoom or a pan in the preview: {movements}")
    points = cv2.goodFeaturesToTrack(before, 320, .002, 13)
    if points is None or len(points) < 25:
        raise ValueError("Too few reference landmarks")
    found, ok, errors = cv2.calcOpticalFlowPyrLK(before, after, points, None,
                                                 winSize=(19, 19), maxLevel=2)
    valid = (ok[:, 0] > 0) & (errors[:, 0] < 12)
    drift = np.linalg.norm((found - points)[valid, 0, :], axis=1)
    residual = cv2.mean(cv2.absdiff(before, after))[0]
    if len(drift) < len(points) * .8 or np.percentile(drift, 95) > 2 or residual > 4:
        raise ValueError(f"Scene changed on return: {len(drift)}/{len(points)} tracked, mean difference {residual:.2f}")
    return dict(samples=idx+1, preview_movements_s=[[round(k/FPS, 3) for k in m] for m in movements],
                opened_s=round(openings[0]/FPS, 3), back_s=round(returned[0]/FPS, 3),
                landmarks=len(points), tracked=len(drift), median_px=round(float(np.median(drift)), 3),
                p95_px=round(float(np.percentile(drift, 95)), 3), mean_difference=round(residual, 3))


def flight(clip):
    """Check both flight previews before, during and after a full map visit.

    realFlightZoom finishes with the flight pulled down. Use its final
    title as a reference, without relying on the exact time of a tap.
    Sample the maps at 10 Hz. Test the card at every normalized frame.
    """
    width, height = 360, 780
    command = [os.environ.get("FFMPEG", "ffmpeg"), "-v", "error", "-nostdin",
               "-threads", "1", "-filter_threads", "1", "-i", str(clip),
               "-vf", f"fps=60,scale={width}:{height}", "-an", "-pix_fmt", "gray",
               "-f", "rawvideo", "-"]
    frames, titles = [], []
    size = width * height
    with subprocess.Popen(command, stdout=subprocess.PIPE) as run:
        while raw := run.stdout.read(size):
            if len(raw) != size:
                raise ValueError("Incomplete flight frame")
            image = np.frombuffer(raw, dtype=np.uint8).reshape(height, width)
            if len(titles) % 6 == 0:
                frames.append(image)
            titles.append(image[537:576, 58:287].copy())
        if run.wait():
            raise RuntimeError("FFmpeg failed")
    if len(titles) < 12 * FPS or np.count_nonzero(titles[-1] > 170) < 160:
        raise ValueError("Missing final flight card")
    present = [cv2.mean(cv2.absdiff(t, titles[-1]))[0] < 5. for t in titles]
    intervals = []
    for i, here in enumerate(present):
        if not here:
            continue
        if not intervals or i != intervals[-1][1] + 1:
            intervals.append([i, i])
        intervals[-1][1] = i
    # A moving card can pass the resting position for a single frame.
    settled = [(a, b) for a, b in intervals if b - a >= 6]
    if len(settled) != 3 or any(b - a < 26 for a, b in settled):
        raise ValueError(f"Expected two expansions with the card still between them: {settled}")

    def at(i):
        return frames[round(i / 6)]

    def region(image):
        return image[108:386, 57:286]

    checks = {}
    for name, (start, end), (back, last) in zip(("route", "airport"), settled, settled[1:]):
        if end - start < 1.5 * FPS or back - end < 1.9 * FPS:
            raise ValueError(f"An early expansion or incomplete {name} visit")
        # Keep the tap indicator, full map controls and bottom bar outside
        # the comparison. Both cameras should preserve scale and longitude.
        preview = region(at(end - 23))
        expanded = at(end + 45)
        strip = expanded[102:620, 49:294]
        # Full-screen city labels are placed independently around the
        # controls. Match geography at the original scale, suppressing text.
        def surface(block):
            return cv2.GaussianBlur(block, (0, 0), 2)
        score = cv2.matchTemplate(surface(strip), surface(preview), cv2.TM_CCOEFF_NORMED)
        _, correlation, _, (x, y) = cv2.minMaxLoc(score)
        dx, dy = x - 8, y - 6
        if abs(dx) > 3 or not 18 <= dy <= 188 or correlation < .76:
            raise ValueError(f"{name}: lost scale or position ({dx}, {dy}, {correlation:.3f})")
        reset = at(back - 32)
        changed = cv2.mean(cv2.absdiff(strip, reset[102:620, 49:294]))[0]
        if changed < 3.:
            raise ValueError(f"No visible {name} reset")
        restored = region(at(back + 21))
        residual = cv2.mean(cv2.absdiff(preview, restored))[0]
        # Keep each 23-pixel motion window on real pixels. Features at
        # the crop edge otherwise track OpenCV's reflected border. The
        # separate whole-image residual still includes the four edges.
        interior = np.zeros_like(preview)
        interior[12:-12, 12:-12] = 255
        landmarks = cv2.goodFeaturesToTrack(preview, 110, .012, 10, mask=interior, blockSize=7)
        if landmarks is None or len(landmarks) < 8:
            raise ValueError(f"Not enough {name} landmarks")
        target, valid, error = cv2.calcOpticalFlowPyrLK(preview, restored, landmarks, None,
                                                       winSize=(23, 23), maxLevel=2)
        ok = (valid[:, 0] > 0) & (error[:, 0] < 12)
        drift = np.linalg.norm((target - landmarks)[ok, 0, :], axis=1)
        if len(drift) < .8 * len(landmarks) or np.percentile(drift, 95) > 1.5 or residual > 4:
            raise ValueError(f"{name} preview not restored: {len(drift)} tracked, mean error {residual:.2f}")
        checks[name] = dict(opened_s=round(end / FPS, 3), back_s=round(back / FPS, 3),
                            x_px=dx, y_px=dy, match=round(correlation, 3),
                            reset_difference=round(changed, 3), tracked=len(drift),
                            landmarks=len(landmarks), p95_px=round(float(np.percentile(drift, 95)), 3),
                            mean_difference=round(residual, 3))
    return dict(samples=len(titles), reference_width=width, visits=checks)


def places(clip):
    """Measure label continuity when a signed sample visit opens and closes.

    The night JFK–LHR recording includes two drags up and one down. The
    preview has larger type than the full map. Follow the blue route near
    London and count neutral, light pixels over Spain and Morocco. Those
    labels are present at both scales. The endpoint badge is outside the
    crop. A disappeared layer leaves only a few scattered city lights.
    """
    command = [os.environ.get("FFMPEG", "ffmpeg"), "-v", "error", "-nostdin",
               "-threads", "1", "-filter_threads", "1", "-i", str(clip),
               "-vf", "fps=60,crop=720:1100:0:100", "-an", "-pix_fmt", "rgb24",
               "-f", "rawvideo", "-"]
    starts, ends, counts, heights = [], [], [], []
    previous = False
    title = None
    with subprocess.Popen(command, stdout=subprocess.PIPE) as run:
        try:
            while data := run.stdout.read(1100 * 720 * 3):
                frame = np.frombuffer(data, np.uint8).reshape((1100, 720, 3))
                header = cv2.cvtColor(frame[580:676, 40:380], cv2.COLOR_RGB2GRAY)
                if title is None:
                    # Ignore the short cold-start fade on untrimmed captures.
                    if len(counts) < FPS // 2:
                        counts.append(None)
                        heights.append(None)
                        continue
                    if np.count_nonzero(header > 190) < 400:
                        raise ValueError("Expected the My Flights title")
                    title = header
                hidden = cv2.mean(cv2.absdiff(title, header))[0] > 6.
                index = len(counts)
                if hidden != previous:
                    (starts if hidden else ends).append(index)
                    previous = hidden
                r, g, b = cv2.split(frame[60:806, 578:613])
                rows = ((r < 110) & (b > 178) & (g > 74)).sum(axis=1)
                if rows.max() < 5:
                    heights.append(None)
                    counts.append(None)
                    continue
                y = int(np.flatnonzero(rows >= max(4, rows.max() * .48))[0]) + 60
                letters = frame[y + 108:y + 322, 394:626]
                mask = cv2.inRange(letters, (112, 112, 112), (255, 255, 255))
                neutral = (letters.max(axis=2) - letters.min(axis=2)) < 44
                counts.append(int(np.count_nonzero((mask > 0) & neutral)))
                heights.append(y)
        finally:
            run.stdout.close()
        if run.wait():
            raise RuntimeError("FFmpeg failed")
    if len(starts) != 1 or len(ends) != 1 or starts[0] < 3 * FPS or ends[0] - starts[0] < FPS:
        raise ValueError(f"Expected one deliberate expansion and return, saw {starts}, {ends}")
    start, end = starts[0], ends[0]
    if end + 8 > len(counts):
        raise ValueError("No settled return")
    report = {}
    for action, lo, hi in (("open", start - 7, start + 27), ("close", end - 23, end + 7)):
        samples = counts[lo:hi]
        positions = heights[lo:hi]
        if None in samples or max(positions) - min(positions) < 230:
            raise ValueError(f"Expected the London route moving vertically during {action}")
        low = min(samples)
        gaps = [i + lo for i, n in enumerate(samples) if n < 275]
        report[action] = dict(start_s=round(lo / FPS, 3), end_s=round(hi / FPS, 3),
                              frames=len(samples), min_bright_pixels=low, missing_frames=len(gaps))
    if any(case["missing_frames"] for case in report.values()):
        raise ValueError(f"Place names blinked during transition {report}")
    return dict(samples=len(counts), transitions=report)


def printed(clip):
    """Check a trimmed, settled Flight Passport, two zooms, pan and zoom out.

    The year, flags and totals must stay fixed. Identify the one intentional
    expansion from the change in header. Track groups of moving landmarks,
    then compare the return to the last pan and Fit to the original world.
    """
    command = [os.environ.get("FFMPEG", "ffmpeg"), "-v", "error", "-nostdin",
               "-threads", "1", "-filter_threads", "1", "-i", str(clip),
               "-vf", "fps=60,scale=360:780", "-an", "-pix_fmt", "gray",
               "-f", "rawvideo", "-"]
    sections, shifts, stills, frames, title = [], [], [], [], None
    with subprocess.Popen(command, stdout=subprocess.PIPE) as run:
        try:
            while raw := run.stdout.read(360 * 780):
                frame = np.frombuffer(raw, np.uint8).reshape((780, 360))
                area = frame[171:358, 5:355].copy()
                header = frame[41:121, 10:350]
                footer = frame[377:659, 10:350]
                if title is None:
                    title, stats = header, footer
                    if np.count_nonzero(stats > 185) < 1500:
                        raise ValueError("Begin with the full Flight Passport report")
                sections.append(cv2.mean(cv2.absdiff(header, title))[0])
                stills.append(cv2.mean(cv2.absdiff(footer, stats))[0])
                shifts.append(cv2.mean(cv2.absdiff(area, frames[-1]))[0] if frames else 0)
                frames.append(area)
        finally:
            run.stdout.close()
        if run.wait():
            raise RuntimeError("FFmpeg failed")

    def runs(signal, threshold, size=7):
        hits = np.flatnonzero(np.asarray(signal) > threshold)
        return [(int(part[0]), int(part[-1])) for part in
                np.split(hits, np.flatnonzero(np.diff(hits) > size) + 1) if len(part) > 3]

    opened = runs(sections, 5.)
    if len(opened) != 1:
        raise ValueError(f"Expected one intentional expansion and return, saw {opened}")
    start, end = opened[0]
    if start < 5 * FPS or end - start < FPS or len(frames) - end < FPS:
        raise ValueError(f"Incomplete journey {start} {end} {len(frames)}")
    motions = runs(shifts[:start - 10], 1.)
    fitted = runs(shifts[end + 16:], 1.)
    if len(motions) != 4 or len(fitted) != 1:
        raise ValueError(f"Expected two zooms, a pan, zoom out, and Fit. Saw {motions}, {fitted}")
    drift = max(stills[:start - 10] + stills[end + 16:])
    if drift > 1.6:
        raise ValueError(f"Changes below the map while reading the report ({drift:.2f})")

    def zoom(lo, hi):
        scale = 1.
        for i in range(max(0, lo - 1), hi, 3):
            a, b = frames[i], frames[min(i + 3, hi)]
            features = cv2.goodFeaturesToTrack(a, 150, .017, 5)
            target, ok, err = cv2.calcOpticalFlowPyrLK(a, b, features, None, winSize=(17, 17), maxLevel=2)
            good = (ok[:, 0] > 0) & (err[:, 0] < 23.)
            if good.sum() < 6:
                raise ValueError("Map landmarks lost")
            transform, mask = cv2.estimateAffinePartial2D(features[good], target[good],
                                                          ransacReprojThreshold=1.6)
            if transform is None or mask.sum() < 5:
                raise ValueError("No coherent movement")
            scale *= np.linalg.norm(transform[0, :2])
        return round(float(scale), 3)

    scales = [zoom(a, b) for a, b in motions]
    if not (min(scales[:2]) > 1.45 and .9 < scales[2] < 1.1 and scales[3] < .84):
        raise ValueError(f"Unexpected map scale changes {scales}")
    returned = cv2.mean(cv2.absdiff(frames[start - 12], frames[end + 18]))[0]
    fitted_world = cv2.mean(cv2.absdiff(frames[0], frames[-1]))[0]
    if max(returned, fitted_world) > 2.:
        raise ValueError(f"Map changed after Back or Fit ({returned:.2f}, {fitted_world:.2f})")
    return dict(samples=len(frames), gestures=[dict(start_s=round(a / FPS, 2), end_s=round(b / FPS, 2),
                                                    scale=s) for (a, b), s in zip(motions, scales)],
                opened_s=round(start / FPS, 2), returned_s=round(end / FPS, 2),
                max_footer_difference=round(drift, 3), back_difference=round(returned, 3),
                fit_difference=round(fitted_world, 3))


def switching(clip):
    """Check the signed London capture, including every frame between actions."""
    command = [os.environ.get("FFMPEG", "ffmpeg"), "-v", "error", "-nostdin",
               "-threads", "1", "-filter_threads", "1", "-i", str(clip),
               "-vf", "fps=60,scale=360:780", "-an", "-pix_fmt", "gray",
               "-f", "rawvideo", "-"]
    titles, corners, maps = [], [], []
    at = iter(round(t*FPS) for t in (.31, 2.1, 4.11, 6.30, 9.18, 10.69, 13.42))
    capture = next(at)
    with subprocess.Popen(command, stdout=subprocess.PIPE) as run:
        try:
            while frame := run.stdout.read(360 * 780):
                if len(frame) != 360 * 780:
                    raise ValueError("Incomplete frame")
                img = np.frombuffer(frame, dtype=np.uint8).reshape((780, 360))
                if not titles:
                    title = img[343:377, 22:145].copy()
                if len(titles) == capture:
                    maps.append(img[85:273, 19:310].copy())
                    capture = next(at, None)
                # Search vertically so the title follows a sheet pull. A
                # full-screen map would lose the title at every position.
                scores = cv2.matchTemplate(img[316:753, 22:145], title, cv2.TM_CCOEFF_NORMED)
                _, score, _, (_, y) = cv2.minMaxLoc(scores)
                titles.append((score, 316+y))
                corners.append(img[39:79, 14:56].copy())
        finally:
            run.stdout.close()
        if run.wait():
            raise RuntimeError("FFmpeg failed")
    return score_switch(titles, corners, maps)


def score_switch(titles, corners, maps):
    if len(titles) < 813 or len(maps) != 7:
        raise ValueError("Incomplete switch recording")
    # The close control in the final, intentional opening is the full-map
    # reference. Look for it even while the layers dialog covers the title.
    close = corners[12*FPS]
    expanded = []
    seen = 0
    for i, ((score, y), corner) in enumerate(zip(titles, corners)):
        t = i/FPS
        if cv2.matchTemplate(corner, close, cv2.TM_CCOEFF_NORMED).item() > .84:
            expanded.append(i)
        if 4.87 <= t < 5.90 or 11.44 <= t < 12.75:
            continue
        if score < .86:
            raise ValueError(f"My Flights disappeared at {t:.3f}s")
        seen += 1
        if 7.89 <= t <= 8.40:
            if not 505 <= y <= 520:
                raise ValueError(f"Sheet did not stay lowered at {t:.3f}s")
        elif not (6.80 < t < 9.08 or 12.74 < t < 13.1) and abs(y-343) > 1:
            raise ValueError(f"Sheet moved unexpectedly at {t:.3f}s")
    if (len(expanded) < 45 or not 11.42*FPS <= expanded[0] < 11.90*FPS
            or not 12.5*FPS < expanded[-1] <= 12.91*FPS or max(np.diff(expanded)) > 1):
        raise ValueError("Expected one uninterrupted full map after the separate tap")

    def diff(a, b):
        return round(cv2.mean(cv2.absdiff(maps[a], maps[b]))[0], 3)

    moves = [diff(0, 1), diff(1, 2), diff(4, 5)]
    drift = [diff(0, 2), diff(2, 3), diff(3, 4), diff(5, 6)]
    if min(moves) < 5 or max(drift) > 4:
        raise ValueError(f"Unexpected gesture motion {moves} or return differences {drift}")
    return dict(samples=len(titles), title_checked=seen,
                full_map_seconds=[round(expanded[i]/FPS, 3) for i in (0, -1)],
                zoom_in_out_pan=moves, drift_after_zoom_menu_pull_and_back=drift)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("clip", type=Path)
    clips = parser.add_mutually_exclusive_group()
    clips.add_argument("--terrain", action="store_true", help="check the regional map and return")
    clips.add_argument("--flight", action="store_true", help="check the lowered flight and airport")
    clips.add_argument("--places", action="store_true", help="check city labels in the signed sample")
    clips.add_argument("--printed", action="store_true", help="check the printed Passport map and report")
    clips.add_argument("--switch", action="store_true", help="check changing actions during a preview tap")
    args = parser.parse_args()
    cv2.setNumThreads(1)
    analyze = (switching if args.switch else printed if args.printed else places if args.places else flight
               if args.flight else regional if args.terrain else measure)
    print(json.dumps(analyze(args.clip), indent=2))


if __name__ == "__main__":
    main()
