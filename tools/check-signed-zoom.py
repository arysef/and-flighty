#!/usr/bin/env python3
"""Exercise a signed Airframe sample build with Android input, outside the test app.

Use a dedicated portrait emulator, with the sample My Flights screen visible
at its initial height. Provide the same release APK that is already installed.
No account, recording, debug bridge inside the app or test package is needed.
The --lowered check repeats both gestures where the flight list was before a pull.
The --interruptions check follows a tap with a menu, sheet pull and a separate pan.
The --rotate check turns an autorotating Android 16 emulator and restores portrait.
The optional API 36 timing pass uses perfetto and the queries in measure-motion.py.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import struct
import subprocess
import tempfile
import time
from xml.etree import ElementTree


PACKAGE = "dev.airframe.personal"
STEPS = ("zoomIn", "zoomOut", "singleTap", "back")


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def shell(command, timeout=30):
    return subprocess.check_output(["adb", "shell", command], text=True, timeout=timeout).strip()


def screen_tree():
    # Never dump personal screen contents to disk or the test report.
    require(PACKAGE + "/dev.airframe.FlightsActivity" in shell("dumpsys activity top | grep ACTIVITY"),
            "Bring the installed sample app to the front")
    xml = subprocess.check_output(["adb", "shell", "-tt", "uiautomator", "dump", "/dev/tty"],
                                  text=True, timeout=20)
    require("<hierarchy" in xml and "</hierarchy>" in xml, "Could not verify the sample screen")
    start = xml.index("<hierarchy")
    return ElementTree.fromstring(xml[start:xml.index("</hierarchy>", start)+12])


def home(*, recenter=False):
    tree = screen_tree()
    values = {node.get(key, "") for node in tree.iter("node") if node.get("package") == PACKAGE
              for key in ("text", "content-desc")}
    require({"Sample trips", "My Flights"} <= values, "Open My Flights in sample mode")
    tops = [int(re.findall(r"\d+", node.get("bounds"))[1]) for node in tree.iter("node")
            if node.get("package") == PACKAGE and node.get("text") == "My Flights"]
    require(tops, "Missing My Flights header")
    if recenter:
        # Zooming in and out around different points changes the focus. Keep
        # the turn check independent of how many timing runs preceded it.
        tabs = [tuple(map(int, re.findall(r"\d+", n.get("bounds")))) for n in tree.iter("node")
                if n.get("package") == PACKAGE and n.get("text") == "My Flights"]
        left, top, right, bottom = max(tabs, key=lambda b: b[1])
        require(top > min(tops), "Missing My Flights tab")
        x, y = (left + right) // 2, (top + bottom) // 2
        shell(f"input swipe {x} {y} {x} {y} 780")
        time.sleep(1.1)
    return min(tops)


def verify(apk):
    require(re.fullmatch(r"emulator-\d+", os.getenv("ANDROID_SERIAL", "")) and
            shell("getprop ro.kernel.qemu") == "1", "Choose a disposable AVD with ANDROID_SERIAL")
    package = shell("dumpsys package " + PACKAGE)
    require("Package [" + PACKAGE + "]" in package and not re.search(
        r"flags=\[.*\bDEBUGGABLE\b", package, re.I), "Install the signed release")
    base = shell("pm path " + PACKAGE).removeprefix("package:")
    require(re.fullmatch(r"/data/app/[-~+/=\w.]+/base\.apk", base), "Expected one installed APK")
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    require(shell("sha256sum " + base).split()[0] == digest, "Installed APK differs")
    subprocess.run(["apksigner", "verify", str(apk)], check=True)
    for name in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        require(shell("settings get global " + name) in ("null", "1", "1.0"), "Restore normal animations")
    return digest, home()


def screenshot():
    # screencap without -p returns raw RGBA. Sample the map and list separately.
    data = subprocess.check_output(["adb", "exec-out", "screencap"], timeout=10)
    width, height, fmt = struct.unpack_from("<III", data)
    prefix = len(data) - width*height*4
    require(fmt in (1, 2) and prefix in (12, 16), "Expected an RGBA or RGBX screenshot")
    return data, width, height, prefix


def sample(top, *, lowered=False):
    data, width, height, prefix = screenshot()
    require(1.7 <= height/width <= 2.3, "Use a portrait phone emulator")

    def region(top, bottom):
        return bytes(data[prefix + 4*(y*width+x) + c]
                     for y in range(round(top*height), round(bottom*height), 5)
                     for x in range(round(.09*width), round(.79*width), 5)
                     for c in range(3))

    if lowered:
        y = top / height
        return (width, height), region(.135, y - .065), region(y + .002, y + .075)
    return (width, height), region(.118, min(.268, top/height-.068)), region(.535, .768)


def script(size, top):
    w, h = size

    def drag(start, end):
        x = round(.459*w)
        y = round(start*h)
        return f"input tap {x} {y}; input swipe {x} {y} {x} {round(end*h)} 612"

    # Small screens can put the card handle above one quarter of the height.
    start = min(.279, top/h-.088)
    require(start >= .163, "Lower the My Flights sheet first")
    distance = min(.167, start-.038)
    y = min(.217, start)
    return [drag(start, start-distance), drag(y, y+distance), f"input tap {round(w*.53)} {round(h*y)}",
            "input keyevent KEYCODE_BACK"]


def verify_gestures(top):
    before = sample(top)
    frames = [before]
    for step, command in zip(STEPS, script(before[0], top)):
        shell(command)
        time.sleep(1.12 if step == "singleTap" else .94)
        frames.append(sample(top))
    home()
    require(all(frame[0] == before[0] for frame in frames), "Screen size changed")

    def difference(i, j, region):
        a, b = frames[i][region], frames[j][region]
        return round(sum(abs(x-y) for x, y in zip(a, b))/len(a), 3)

    report = dict(zoom_in=difference(0, 1, 1), zoom_out=difference(1, 2, 1),
                  list_drift=max(difference(0, n, 2) for n in (1, 2, 4)),
                  list_replaced=difference(2, 3, 2), back_drift=difference(2, 4, 1))
    require(min(report["zoom_in"], report["zoom_out"]) > 3 and report["list_drift"] < 4 and
            report["list_replaced"] > 5 and report["back_drift"] < 4,
            f"Gesture check failed. Mean RGB differences {report}")
    return before[0], report


def verify_lowered(size, top):
    """Every tap starts on pixels the list covered at the original stop."""
    width, height = size
    x = round(width * .448)
    shell(f"input swipe {x} {top + round(height*.018)} {x} {round(height*.825)} 570")
    time.sleep(.85)
    low = home()
    require(low - top > .09 * height and low < .8 * height, "The sheet did not settle lower")
    start = low - round(.069 * height)
    require(start > top, "No newly exposed region available")
    frames = [sample(low, lowered=True)]
    commands = [f"input tap {x} {start}; input swipe {x} {start} {x} {start - round(.157*height)} 667",
                f"input tap {x} {start}; input swipe {x} {start} {x} {start + round(.112*height)} 597",
                f"input tap {x} {start}", "input keyevent KEYCODE_BACK"]
    for step, command in zip(STEPS, commands):
        shell(command)
        time.sleep(1.16 if step == "singleTap" else .93)
        frames.append(sample(low, lowered=True))
    back = home()
    require(all(f[0] == size for f in frames), "Screen size changed")
    require(back == low, "Back did not restore the lowered sheet")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(.85)
    require(home() == top, "Back did not restore the original stop")

    def diff(a, b, region):
        left, right = frames[a][region], frames[b][region]
        return round(sum(abs(p-q) for p, q in zip(left, right)) / len(left), 3)

    report = dict(rest_y=top, lowered_y=low, tap_y=start, returned_y=back,
                  zoom_in=diff(0, 1, 1), zoom_out=diff(1, 2, 1),
                  title_drift=max(diff(0, i, 2) for i in (1, 2, 4)),
                  title_replaced=diff(2, 3, 2), back_drift=diff(2, 4, 1))
    require(min(report["zoom_in"], report["zoom_out"]) > 3 and report["title_drift"] < 4 and
            report["title_replaced"] > 5 and report["back_drift"] < 4,
            f"Gesture in revealed area failed {report}")
    return report


def verify_interruptions(size, top):
    """Another action can claim the next press during a pending preview tap."""
    w, h = size
    require(home(recenter=True) == top, "Restore the middle stop before testing")
    before = sample(top)
    x, y = round(w*.46), round(top*.59)
    tap = f"input tap {x} {y}; sleep .081; "

    def without_expansion(context):
        tree = screen_tree()
        values = {node.get(key, "") for node in tree.iter("node") if node.get("package") == PACKAGE
                  for key in ("text", "content-desc")}
        require({"My Flights", "Sample trips"} <= values and "Close map" not in values,
                f"Stale tap opened the full map during {context}")
        return tree

    def difference(a, b, part):
        first, second = a[part], b[part]
        require(len(first) == len(second), "Display size changed")
        return round(sum(abs(p-q) for p, q in zip(first, second)) / len(first), 3)

    # The preview is still mounted under a drawer. Closing the drawer must
    # reveal the original sheet, not a map opened by the preceding tap.
    tree = without_expansion("setup")
    layers = [n for n in tree.iter("node") if n.get("package") == PACKAGE
              and n.get("content-desc") == "Map layers"]
    require(len(layers) == 1, "Expected one sample Map layers control")
    l, t, r, b = map(int, re.findall(r"\d+", layers[0].get("bounds")))
    shell(tap + f"input tap {(l+r)//2} {(t+b)//2}")
    time.sleep(.87)
    require(any(n.get("text") == "Map layers" and n.get("package") == PACKAGE
                for n in screen_tree().iter("node")), "Second press missed Map layers")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(.92)
    without_expansion("the layer menu")
    require(home() == top, "Sheet moved under the layer menu")
    base = sample(top)
    report = {"menu_back_map_drift": difference(before, base, 1)}

    # The old press is over the Earth. The next one begins on the title.
    sheet_x = round(.367*w)
    shell(tap + f"input swipe {sheet_x} {top+round(h*.022)} {sheet_x} {round(h*.846)} 496")
    time.sleep(.8)
    without_expansion("a sheet pull")
    low = home()
    require(low - top > .085*h, "The delayed tap swallowed the sheet gesture")
    # System Back can be handled by the sheet without the map seeing
    # a new contact. A tap just before Back must not reopen the map.
    shell(tap + "input keyevent KEYCODE_BACK")
    time.sleep(.83)
    without_expansion("Android Back")
    restored = home()
    require(restored == top, "Pull did not restore after Back")
    report.update(rest_y=top, lowered_y=low, tap_then_back_y=restored)

    # A new press far from the old point should start an ordinary pan.
    before = sample(top)
    shell(f"input tap {round(w*.25)} {y}; sleep .082; "
          f"input swipe {round(w*.69)} {y} {round(w*.37)} {y} 419")
    time.sleep(.87)
    without_expansion("a pan")
    after = sample(top)
    report.update(pan_change=difference(before, after, 1), list_drift=difference(before, after, 2))
    require(home(recenter=True) == top, "Pan changed the sheet stop")
    report["return_drift"] = difference(before, sample(top), 1)
    require(report["pan_change"] > 3 and max(report[k] for k in
            ("list_drift", "menu_back_map_drift", "return_drift")) < 4,
            f"Interruption check failed {report}")
    return report


def verify_rotation(size, top):
    """Compare the same central patch in physical pixels across both turns."""
    def settings():
        return (shell("wm user-rotation"), shell("settings get system accelerometer_rotation"),
                shell("settings get system user_rotation"))

    original = settings()
    require(original == ("free", "1", "0"), "Use normal portrait auto-rotation on the test emulator")
    w, h = size

    def patch(wide=False):
        time.sleep(1.35)
        require(PACKAGE + "/dev.airframe.FlightsActivity" in shell("dumpsys activity top | grep ACTIVITY"),
                "Sample app no longer in front")
        data, width, height, prefix = screenshot()
        require((width, height) == ((h, w) if wide else (w, h)), "Rotation did not settle")
        # Keep identical physical radii on both displays. Exclude the map
        # buttons and the expanded sheet's footer, which are free to reflow.
        step = min(width, height) * .64 / 104
        return bytes(data[prefix + 4 * (int(height * .464 + y * step) * width +
                                         int(width * .5 + x * step)) + c]
                     for y in range(-44, 22) for x in range(-52, 52) for c in range(3))

    def zoom(width, height, x):
        x = round(width*x)
        y = round(height*.547)
        end = y - round(min(width, height)*.289)
        shell(f"input tap {x} {y}; input swipe {x} {y} {x} {end} 656")

    def diff(a, b):
        return round(sum(abs(x-y) for x, y in zip(a, b))/len(a), 3)

    require(home(recenter=True) == top, "Starting sheet position changed")
    shell(script(size, top)[2])
    start = patch()
    zoom(w, h, .28)
    near = patch()
    try:
        shell("wm user-rotation lock 1")
        wide = patch(True)
        zoom(h, w, .575)
        closer = patch(True)
        shell("wm user-rotation lock 0")
        returned = patch()
    finally:
        try:
            shell("wm user-rotation lock 0")
        finally:
            shell("wm user-rotation free")
        time.sleep(.7)
        require(settings() == original, "Failed to restore emulator rotation")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(.93)
    require(home() == top, "Back after rotation did not restore the preview")
    result = dict(portrait_zoom=diff(start, near), to_landscape=diff(near, wide),
                  landscape_zoom=diff(wide, closer), to_portrait=diff(closer, returned),
                  rotation_restored=True, recentered_before_turn=True)
    # A station lozenge can grow from "JFK" to "New York JFK" and
    # some labels must move when the screen narrows. Keep the uncapped
    # values above, but bound the contribution of these high-contrast
    # outliers when testing whether the underlying geography moved.
    def ground(a, b):
        return round(sum(min(abs(x-y), 12) for x, y in zip(a, b))/len(a), 3)

    result["ground_to_landscape"] = ground(near, wide)
    result["ground_to_portrait"] = ground(closer, returned)
    require(min(result["portrait_zoom"], result["landscape_zoom"]) > 3 and
            max(result["ground_to_landscape"], result["ground_to_portrait"]) < 3,
            f"Inconsistent picture after rotation: {result}")
    return result


def timing(size, top):
    # Independent of screenshots. Inputs and the log markers are on the guest.
    checks = runpy.run_path(str(Path(__file__).with_name("measure-motion.py")))
    adb = checks["adb"]
    config = checks["CONFIG"].replace("duration_ms: 23000", "duration_ms: 7900")
    dst = "/data/misc/perfetto-traces/airframe-" + os.urandom(8).hex() + ".trace"
    with tempfile.TemporaryDirectory() as folder:
        trace = Path(folder)/"signed.trace"
        try:
            with subprocess.Popen(["adb", "shell", "perfetto", "--txt", "-c", "-", "-o", dst],
                                  stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, text=True) as proc:
                proc.stdin.write(config)
                proc.stdin.close()
                time.sleep(.55)
                require(proc.poll() is None, "Could not start FrameTimeline")
                shell("; ".join(f"log -t TravelTiming '{name} ms'; {command}; "
                                f"log -t TravelTiming '{name} input-end'; sleep 1.05"
                                for name, command in zip(STEPS, script(size, top))) +
                      "; log -t TravelTiming 'done ms'")
                require(proc.wait(timeout=10) == 0, "Could not finish FrameTimeline")
            adb("pull", dst, str(trace))
        finally:
            adb("shell", "rm", "-f", dst)
        with checks["TraceProcessor"](trace=str(trace)) as tp:
            names = [row.step for row in tp.query(checks["STEPS"] + " order by ts")]
            require(names == [*STEPS, "done"], "Incomplete timing markers")
            query = checks["FRAMES"].replace(checks["PACKAGE"], PACKAGE)
            result = [dict(vars(row)) for row in tp.query(query)]
            end_query = """select ts, substr(msg,1,instr(msg,' ')-1) as step from android_logs
                           where tag='TravelTiming' and msg like '% input-end' order by ts"""
            input_ends = {r.step: r.ts for r in tp.query(end_query)}
            require(list(input_ends) == list(STEPS), "Missing input end markers")
            checks["add_intervals"](tp, result, PACKAGE, input_ends)
            for row in result:
                if row["step"] in ("zoomIn", "zoomOut"):
                    require(row.get("intervals_before_input_end", 0) > 0, "Missing active zoom interval")
            for step in result:
                del step["mark"]
                require(step.get("display_intervals_ms"), "Missing display frames for " + step["step"])
            require([r["step"] for r in result] == list(STEPS), "Missing application frames")
    home()
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--runs", default=0, type=int, choices=range(0, 11),
                        help="Optional independent FrameTimeline runs on Android 16")
    parser.add_argument("--lowered", action="store_true",
                        help="also repeat both gestures after lowering the My Flights sheet")
    parser.add_argument("--interruptions", action="store_true",
                        help="switch to a menu, pull the list or start a new pan before the tap timeout")
    parser.add_argument("--rotate", action="store_true",
                        help="turn an API 36 phone emulator while zoomed and verify both orientations")
    args = parser.parse_args()
    os.umask(0o077)
    digest, top = verify(args.apk)
    api = int(shell("getprop ro.build.version.sdk"))
    require(not args.runs or api == 36, "Timing requires API 36")
    require(not args.rotate or api == 36, "Rotation requires API 36")
    size, visual = verify_gestures(top)
    report = dict(apk=args.apk.name, sha256=digest, api=api, size=size,
                  mean_rgb_differences=visual, timing=[timing(size, top) for _ in range(args.runs)])
    if args.interruptions:
        report["interruptions"] = verify_interruptions(size, top)
    if args.lowered:
        report["after_pull"] = verify_lowered(size, top)
    if args.rotate:
        report["rotation"] = verify_rotation(size, top)
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
