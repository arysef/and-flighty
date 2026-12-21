#!/usr/bin/env python3
"""Measure the travel flows on a dedicated API 36 Android emulator.

Build ./gradlew -PprofileMotion :app:assembleDebug :app:assembleDebugAndroidTest
from the project root. Set ANDROID_SERIAL to the emulator and use Python 3.10+
with perfetto==0.60.0 in a virtual environment. The first local analysis may
download the trace processor. No movies, account files or logs are uploaded.
"""
import argparse
import json
import os
import re
import subprocess
import tempfile
import time
from collections import Counter
from pathlib import Path

from perfetto.trace_processor import TraceProcessor

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "dev.airframe.personal.debug"
FLOWS = {
    # Each trace must contain both markers and a successful test result.
    "flight": ("realFlightAndAirportMaps", "openFlight", "finishFlight"),
    "flight-zoom": ("realFlightZoom", "openLeg", "done"),
    "regional": ("realTimeRegionalFlight", "regionalFlight", "finishRegional"),
    "gates": ("globeToPhotographedGatesWithCachedImages", "approach", "finishPhoto"),
    "arrival": ("realArrivalAndGateChange", "atGate", "arrivalDone"),
    "first-tap": ("firstTapAfterRaisingTheListOpensTheFlight", "lowerThroughList", "openedFirstTry"),
    "tabs": ("realGlobeTravel", "lower", "done"),
    "zoom": ("realOneHandZoom", "holdZoom", "done"),
    "handoff": ("realOneHandZoom", "holdZoom", "done"),
    "terrain": ("realOneHandZoom", "reachRegion", "done"),
    "landing": ("realTimeLanding", "airborne", "finishLanding"),
    "early-landing": ("realTimeLandingDuringOpen", "airborne", "finishLanding"),
    "history-search": ("realPastFlightSearch", "historyBook", "finishHistory"),
    "passport": ("realTimePassport", "openBook", "finishBook"),
    "print-zoom": ("realTimePassport", "openBook", "finishBook"),
    "annual": ("realTimeAnnual", "annualBook", "finishAnnual"),
    "calendar": ("realTimeCalendar", "findNumber", "finishDates"),
    "friends": ("realTimeFriends", "openFriends", "finishFriends"),
    "changes": ("realTimeChanges", "search", "done"),
    "preview": ("realTimePreviewRemoval", "search", "done"),
}
CONFIG = """
buffers: { size_kb: 8192 fill_policy: RING_BUFFER }
duration_ms: 23000
data_sources: { config { name: "android.surfaceflinger.frametimeline" } }
data_sources: { config {
 name: "android.log"
 android_log_config { log_ids: LID_DEFAULT filter_tags: "TravelTiming" }
} }
"""
STEPS = """
select ts, lead(ts) over (order by ts) ends, substr(msg,1,instr(msg,' ')-1) as step
from android_logs where tag='TravelTiming' and msg like '% ms'
"""
# One UI appends a process identifier before the layer number. AOSP uses a bare #.
FRAMES = f"""
with steps as ({STEPS}), frames as (
  select s.step, s.ts as mark, a.dur, a.jank_type, a.present_type
  from actual_frame_timeline_slice a join steps s on a.ts >= s.ts and a.ts < s.ends
  where a.layer_name glob '*dev.airframe.personal.debug/dev.airframe.FlightsActivity*#*'
     or a.layer_name glob '*dev.airframe.personal.debug/androidx.activity.ComponentActivity*#*'
)
select step, mark, count(*) n, sum(jank_type like '%App Deadline Missed%') late,
  sum(present_type='Dropped Frame') dropped, sum(present_type='Late Present') presented_late,
  round(max(dur)/1e6,1) max_ms from frames group by step, mark order by mark
"""


# A dropped app update can share a display frame with another app buffer.
# Use the compositor's finish for presentation intervals. App finish measures
# rendering and posting. A steady interval cannot establish unchanged motion.
VISIBLE = f"""
with steps as ({STEPS}),
screen as (
  select display_frame_token frame, max(ts+dur) shown
  from actual_frame_timeline_slice
  where layer_name is null and display_frame_token>0 and dur>=0
    and present_type in ('Early Present','Late Present','On-time Present')
  group by display_frame_token
),
app as (
  select a.ts, a.upid, a.layer_name, a.present_type, a.display_frame_token frame
  from actual_frame_timeline_slice a
  where a.layer_name glob '*dev.airframe.personal.debug/dev.airframe.FlightsActivity*#*'
     or a.layer_name glob '*dev.airframe.personal.debug/androidx.activity.ComponentActivity*#*'
),
visible as (
  select distinct upid, layer_name, frame, shown
  from app join screen using(frame)
  where present_type in ('Early Present','Late Present','On-time Present')
)
"""
DISPLAY = VISIBLE + """,
cadence as (
  select *, lag(shown) over (partition by upid,layer_name order by shown,frame) prev,
            lead(shown) over (partition by upid,layer_name order by shown,frame) next
  from visible
)
select steps.ts mark, round((a.ts-steps.ts)/1e6,1) offset_ms,
  c.shown is not null shared,
  round((c.shown-c.prev)/1e6,1) preceding_ms,
  round((c.next-c.shown)/1e6,1) following_ms
from app a join steps on a.ts>=steps.ts and a.ts<steps.ends
left join cadence c using(upid,layer_name,frame)
where a.present_type='Dropped Frame' order by a.ts
"""


def add_intervals(tp, rows, package=PACKAGE, input_ends=None):
    """Group distinct presented frames for each marked step and surface.

    A Late Present classification can last many frames after a single slow
    draw. Report the observed intervals separately. Only compare successive
    frames of the same layer. Pauses in a script or an idle screen can also
    produce long intervals, so these are not themselves counts of stutters.
    """
    sql = VISIBLE.replace(PACKAGE, package) + """
    select distinct steps.ts mark, a.upid, a.layer_name, a.frame, v.shown
    from app a join steps on a.ts >= steps.ts and a.ts < steps.ends
    join visible v using(upid, layer_name, frame)
    where a.present_type in ('Early Present','Late Present','On-time Present')
    order by mark, a.upid, a.layer_name, v.shown, a.frame
    """
    samples = {row["mark"]: row for row in rows}
    last = {}
    for point in tp.query(sql):
        row = samples[point.mark]
        key = point.mark, point.upid, point.layer_name
        row["presentations"] = row.get("presentations", 0) + 1
        if input_ends is not None:
            # Input events on the guest and display times share the trace
            # clock. A refresh after the command may be the last finger
            # position or a texture update. Keep it in the complete series.
            end = input_ends[row["step"]]
            row["input_end_ms"] = round((end - point.mark) / 1e6, 2)
            row.setdefault("first_presentation_ms", round((point.shown - point.mark) / 1e6, 2))
            if key in last and point.shown <= end:
                row["intervals_before_input_end"] = row.get("intervals_before_input_end", 0) + 1
        if key in last:
            gap = round((point.shown - last[key]) / 1e6, 2)
            row.setdefault("display_intervals_ms", []).append(gap)
        last[key] = point.shown


def adb(*args, timeout=35, **options):
    return subprocess.run(["adb", *args], text=True, check=True, capture_output=True,
                          timeout=timeout, **options).stdout.strip()


def inspect(path, flow):
    _, start, end = FLOWS[flow]
    with TraceProcessor(trace=str(path)) as tp:
        markers = [row.step for row in tp.query(STEPS + " order by ts")]
        if not markers or markers[0] != start or markers[-1] != end:
            raise RuntimeError(f"Missing markers in {flow} trace. Recorded {markers}")
        if flow in ("landing", "early-landing") and not {"wheelContact", "gatePending",
                                                          "gateConfirmed", "backFromArrival"} <= set(markers):
            raise RuntimeError("Incomplete landing or gate update")
        if flow == "history-search" and not {"reachHistory", "startHistory", "numberMatch",
                                             "showHistoryFilters", "hideHistoryFilters", "pullHistory"} <= set(markers):
            raise RuntimeError("Incomplete Passport history search")
        if flow == "print-zoom" and not {"printZoom", "printDetail", "printPan", "printOut",
                                         "expandAtlas", "backToBook", "fitPrint"} <= set(markers):
            raise RuntimeError("Incomplete printed map visit")
        if flow == "handoff" and not {"pullZoom", "expandOnce", "resetRoute", "closeFull"} <= set(markers):
            raise RuntimeError("Expected the adjusted camera and the route reset")
        rows = [dict(row.__dict__) for row in tp.query(FRAMES)]
        add_intervals(tp, rows)
        dropped = {row["mark"]: row for row in rows if row["dropped"]}
        if dropped:
            for event in tp.query(DISPLAY):
                target = dropped[event.mark].setdefault("drop_context", [])
                target.append(dict(offset_ms=event.offset_ms, shared=bool(event.shared),
                                   preceding_ms=event.preceding_ms, following_ms=event.following_ms))
            for row in dropped.values():
                if len(row.get("drop_context", [])) != row["dropped"]:
                    raise RuntimeError("Inconsistent frame accounting for " + row["step"])
    if not rows or not any(row["step"] == start for row in rows):
        raise RuntimeError("No flight surfaces found. Check the AVD, sample mode and installed build.")
    return rows


def trace(flow, folder, index, keep):
    method = FLOWS[flow][0]
    dst = folder / f"{flow}-{index}.trace"
    remote = "/data/misc/perfetto-traces/airframe-" + os.urandom(8).hex() + ".trace"
    with subprocess.Popen(["adb", "shell", "perfetto", "--txt", "-c", "-", "-o", remote],
                          stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, text=True) as capture:
        capture.stdin.write(CONFIG)
        capture.stdin.close()
        try:
            time.sleep(0.45)
            if capture.poll() is not None:
                raise RuntimeError("FrameTimeline failed to start")
            # Timing must never depend on access to the live imagery service.
            options = {
                "gates": ("-e", "publicPhotos", "cache"),
                "print-zoom": ("-e", "printZoom", "yes", "-e", "theme", "Dark"),
                "handoff": ("-e", "transferZoom", "yes", "-e", "theme", "Dark"),
                "terrain": ("-e", "deepZoom", "yes", "-e", "theme", "Dark"),
                "regional": ("-e", "regionalPhoto", "cache", "-e", "theme", "Dark"),
                "landing": ("-e", "regionalPhoto", "cache", "-e", "theme", "Dark"),
                "early-landing": ("-e", "regionalPhoto", "cache", "-e", "theme", "Dark"),
                "history-search": ("-e", "theme", "Dark"),
            }.get(flow, ())
            result = adb("shell", "am", "instrument", "-w", "-e", "realtime", "yes", *options, "-e", "class",
                         "dev.airframe.RealtimeTripDeviceTest#" + method,
                         PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=62)
            if "OK (1 test)" not in result:
                raise RuntimeError(result[-1300:])
            if capture.wait(timeout=28):
                raise RuntimeError("Perfetto failed")
            adb("pull", remote, str(dst))
        finally:
            if capture.poll() is None:
                capture.wait(timeout=28)
            adb("shell", "rm", "-f", remote)
    rows = inspect(dst, flow)
    dst.with_suffix(".json").write_text(json.dumps(rows, indent=2) + "\n")
    if not keep:
        dst.unlink()
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("flows", choices=FLOWS, nargs="+")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--install", action="store_true", help="Install the separate timing app and its tests")
    parser.add_argument("--keep", action="store_true", help="Keep raw traces locally in addition to summaries")
    args = parser.parse_args()
    if args.runs < 1 or args.runs > 50:
        parser.error("Select 1–50 runs.")
    if not re.fullmatch("emulator-[0-9]+", os.getenv("ANDROID_SERIAL", "")) or (
        adb("shell", "getprop", "ro.kernel.qemu") != "1" or
        adb("shell", "getprop", "ro.build.version.sdk") != "36"
    ):
        parser.error("Select an isolated API 36 sample emulator with ANDROID_SERIAL.")
    for key in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        scale = adb("shell", "settings", "get", "global", key)
        if scale not in ("null", "1", "1.0"):
            parser.error("Use normal animation speeds on the test emulator.")
    os.umask(0o077)
    if args.install:
        root = ROOT / "app/build/outputs/apk"
        for apk in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
            if "Success" not in adb("install", "--no-streaming", "-r", "-t", str(root / apk)):
                raise RuntimeError("Could not install the timing build")
    package = adb("shell", "dumpsys", "package", PACKAGE)
    if f"Package [{PACKAGE}]" not in package or re.search(r"flags=\[.*\bDEBUGGABLE\b", package, re.I):
        parser.error("Build with -PprofileMotion and pass --install.")
    output = ROOT / "artifacts"
    output.mkdir(exist_ok=True)
    folder = Path(tempfile.mkdtemp(prefix="timing-", dir=output))
    print("Summaries", folder, flush=True)
    for flow in args.flows:
        totals = {}
        for index in range(1, args.runs + 1):
            rows = trace(flow, folder, index, args.keep)
            for row in rows:
                for key in (row["step"], "entire run"):
                    totals.setdefault(key, Counter()).update({k: row[k] for k in ("n", "late", "dropped")})
            print(flow, index, "complete", flush=True)
        for name, row in totals.items():
            print(f"{name:24} {row['late']:3}/{row['n']:<5} missed deadline    {row['dropped']:3} dropped")
        (folder / (flow + "-total.json")).write_text(json.dumps(totals, indent=2) + "\n")


if __name__ == "__main__":
    main()
