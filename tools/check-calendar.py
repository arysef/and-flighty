"""Exercise a real calendar change and a natural WorkManager wake-up.

Run with ANDROID_SERIAL set to an isolated, online Android Studio emulator.
No account, calendar access to personal devices, clock change or job forcing.
Builds a disposable app. Only service responses and the account are fixtures.
"""
import argparse
import json
import os
import re
import shlex
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SERIAL = os.environ.get("ANDROID_SERIAL", "")
APP = "dev.airframe.personal.calendarprobe"
ACCOUNT = "airframe-check@example.invalid"
NAME = "AirframeCalendarCheck"
CAL = "content://com.android.calendar/calendars"
LOCAL = "?caller_is_syncadapter=true&account_name=airframe-check%40example.invalid&account_type=LOCAL"
EVENTS = "content://com.android.calendar/events"


def require(value, reason):
    if not value:
        raise RuntimeError(reason)
    return value


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *map(str, args)],
                                   text=True, timeout=100).strip()


def shell(*args):
    return adb("shell", shlex.join(map(str, args)))


def check_emulator():
    require(re.fullmatch(r"emulator-[0-9]+", SERIAL), "Choose a disposable emulator")
    require(shell("getprop", "ro.kernel.qemu") == "1" and
            shell("getprop", "ro.hardware") == "ranchu", "Android Studio emulator required")


def build(dest):
    for name in ["gradlew", "build.gradle", "gradle.properties", "settings.gradle"]:
        shutil.copy2(ROOT / name, dest / name)
    for name in ["gradle/wrapper", "app/src/main", "app/src/debug"]:
        shutil.copytree(ROOT / name, dest / name)
    for source in (ROOT / "app").glob("*.pro"):
        shutil.copy2(source, dest / "app")
    build_file = (ROOT / "app/build.gradle").read_text()
    require(build_file.count("applicationIdSuffix '.debug'") == 1, "Debug configuration changed")
    build_file = build_file.replace("applicationIdSuffix '.debug'", "applicationIdSuffix '.calendarprobe'")
    build_file = build_file.replace("androidTestImplementation 'com.squareup.okhttp3:mockwebserver:",
                                    "debugImplementation 'com.squareup.okhttp3:mockwebserver:")
    (dest / "app/build.gradle").write_text(build_file)
    repo = dest / "app/src/main/java/dev/airframe/Repository.kt"
    text = repo.read_text()
    init = "val repo by lazy { Repository(this) }"
    hook = "        repo.start()\n"
    require(text.count(init) == 1 and text.count(hook) == 1, "Application setup changed")
    text = text.replace(init, "val repo by lazy { ProbeProvider.open(this) }")
    repo.write_text(text.replace(hook, hook + "        ProbeProvider.prepare(this,repo)\n"))
    # Instrument only this disposable copy. Observe an actual OS
    # broadcast independently of the periodic and calendar workers.
    receiver = repo.with_name("TimetableAlarm.kt")
    source = receiver.read_text()
    start = "        val pending=goAsync()"
    require(source.count(start) == 1, "Timetable receiver changed")
    receiver.write_text(source.replace(start, '        ProbeProvider.mark("timetable wake")\n' + start))
    package = dest / "app/src/debug/java/dev/airframe"
    package.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ROOT / "tools/calendar-probe/ProbeProvider.kt", package)
    subprocess.run(["./gradlew", "--console=plain", "-q", ":app:assembleDebug"],
                   cwd=dest, check=True, timeout=600)
    return dest / "app/build/outputs/apk/debug/app-debug.apk"


def fixture():
    rows = shell("content", "query", "--uri", CAL, "--projection", "_id",
                 "--where", f"name='{NAME}' AND account_name='{ACCOUNT}' AND account_type='LOCAL'")
    if "No result found" in rows:
        return None
    ids = re.findall(r"_id=(\d+)", rows)
    require(len(ids) == 1, "Could not identify the temporary calendar")
    return ids[0]


def insert(uri, **fields):
    args = [x for k, v in fields.items() for x in ("--bind", k + ":" + v)]
    require(not shell("content", "insert", "--uri", uri, *args), "Calendar insert failed")


def available():
    return shell("pm", "list", "packages", APP) == "package:" + APP


def process():
    try:
        return shell("pidof", APP)
    except subprocess.CalledProcessError as error:
        if error.returncode != 1:
            raise
        return ""


def read(file):
    return shell("run-as", APP, "cat", "files/" + file)


def booking(ident, number, start, separator=" "):
    require(fixture() == ident, "Temporary calendar changed")
    at = int(shell("date", "+%s%3N"))
    title = "Flight to London (ZX" + separator + number + ")"
    insert(EVENTS, calendar_id="l:" + ident, title="s:" + title,
           eventLocation="s:New York JFK", dtstart="l:" + str(start),
           dtend="l:" + str(start + 7 * 3600000), eventTimezone="s:America/New_York",
           eventStatus="i:1")
    if separator != " ":
        titles = shell("content", "query", "--uri", EVENTS, "--projection", "title",
                       "--where", "calendar_id=" + ident)
        require(title in titles, "Calendar did not retain the test separator")
    return at


def itinerary(ident, starts, separator):
    from datetime import datetime
    from zoneinfo import ZoneInfo

    require(fixture() == ident, "Temporary calendar changed")

    def clock(start, zone):
        return datetime.fromtimestamp(start / 1000, ZoneInfo(zone)).strftime("%Y-%m-%d %H:%M")

    legs = (f"ZX{separator}416 JFK-LHR {clock(starts[1], 'America/New_York')}; "
            f"ZX 418 LHR-CDG {clock(starts[2], 'Europe/London')}")
    at = int(shell("date", "+%s%3N"))
    # API 28 passes literal colons through. API 36 treats them as
    # delimiters in the content CLI. Verify the provider text in either case.
    sdk = int(shell("getprop", "ro.build.version.sdk"))
    binding = legs if sdk == 28 else legs.replace(":", r"\:")
    insert(EVENTS, calendar_id="l:" + ident, title="s:Connecting flights",
           description="s:" + binding,
           dtstart="l:" + str(starts[1]), dtend="l:" + str(starts[2] + 90 * 60000),
           eventTimezone="s:America/New_York", eventStatus="i:1")
    notes = shell("content", "query", "--uri", EVENTS, "--projection", "description",
                  "--where", "calendar_id=" + ident)
    require(legs in notes, "Calendar did not retain both itinerary rows")
    return at


def wait_line(text, seconds, interval=2, occurrence=1):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        matches = [line for line in read("trial.log").splitlines() if text in line]
        if len(matches) >= occurrence:
            return matches[occurrence-1].split(maxsplit=2)
        time.sleep(interval)
    raise RuntimeError("Did not observe " + text)


def screen_off():
    return "mWakefulness=Asleep" in shell("dumpsys", "power")


def pending_timetable():
    return any("tag=" in line and APP in line and "TimetableAlarm" in line
               for line in shell("dumpsys", "alarm").splitlines())


def connected():
    return re.search(r"Active default network: [0-9]+", shell("dumpsys", "connectivity")) is not None


def restore(wifi):
    check_emulator()
    shell("cmd", "connectivity", "airplane-mode", "disable")
    shell("svc", "wifi", "enable" if wifi == "1" else "disable")
    for _ in range(25):
        if (connected() and shell("settings", "get", "global", "wifi_on") == wifi
                and shell("settings", "get", "global", "airplane_mode_on") == "0"):
            return
        time.sleep(1)
    raise RuntimeError("Could not verify restored emulator network")


def restart_emulator(calendar):
    # Wait for a new boot, unlock and restored provider access without
    # launching Airframe or dispatching a job on its behalf.
    check_emulator()
    require(available() and fixture() == calendar, "Missing isolated fixture")
    old_boot = shell("cat", "/proc/sys/kernel/random/boot_id")
    require(old_boot and connected(), "Emulator is offline")
    adb("reboot")
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        time.sleep(3)
        try:
            adb("wait-for-device")
            if (shell("getprop", "sys.boot_completed") == "1" and
                    shell("cat", "/proc/sys/kernel/random/boot_id") != old_boot and
                    shell("am", "get-started-user-state", "0") == "RUNNING_UNLOCKED" and connected()):
                break
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            continue
    else:
        raise RuntimeError("No new unlocked emulator boot")
    check_emulator()
    require(available() and fixture() == calendar, "Test calendar missing after reboot")
    # The system is allowed to launch its boot receivers. The next
    # booking must still start with no app process.
    time.sleep(24)
    shell("am", "kill", APP)
    time.sleep(3)
    require(not process(), "A boot job is still running")


def restore_read_access():
    """Mimic switching from Airframe to Settings, granting access and coming back."""
    current = require(process(), "No process at the start of the permission test")
    wait_line(f"{current} change-watch pending=1", 15)
    shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(1)
    shell("pm", "revoke", APP, "android.permission.READ_CALENDAR")
    time.sleep(2)
    shell("am", "start", "-W", "-n", APP + "/dev.airframe.MainActivity")
    restarted = require(process(), "No process while calendar access is unavailable")
    require(restarted != current, "Expected a restart after revoking calendar access")
    wait_line(f"{restarted} scan busy=false linked=0 waiting=0 error=true", 25)
    wait_line(f"{restarted} change-watch pending=0", 12)
    require(not any(s in read("trial.log") for s in (" lookup ", " save ")),
            "Unexpected booking traffic before calendar access returned")
    shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(2)
    require(process() == restarted, "The no-access process exited while in Settings")
    started = int(shell("date", "+%s%3N"))
    shell("pm", "grant", APP, "android.permission.READ_CALENDAR")
    shell("am", "start", "-W", "-n", APP + "/dev.airframe.MainActivity")
    time.sleep(5)
    require(process() == restarted, "Grant must return to the existing process")
    lines = read("trial.log").splitlines()
    access = [line for line in lines if f"{restarted} scan busy=false linked=0 waiting=0 error=false" in line
              and int(line.split()[0]) >= started]
    require(access, "Expected a new successful scan on return from Settings")
    watches = [int(line.split()[-1].split("=")[1]) for line in lines
               if f"{restarted} change-watch pending=" in line]
    require(watches and max(watches) <= 1, "Expected at most one active watch")
    print(f"Read access restored in place. Scan passed. Change watchers pending: {watches[-1]}.", flush=True)
    return dict(restarted_without_permission=True, resumed_same_process=True,
                foreground_check_finished=True, pending_after_restore=watches[-1])


def execute(apk, timeout, sleep_screen, twice, offline, reboot, interrupt_save, late_schedule,
            empty_twice, retry_offline, busy, typography, idle_seconds=0, grouped=False, restore_access=False):
    check_emulator()
    require(not available() and fixture() is None, "Use a fresh emulator without a prior fixture")
    require("mWakefulness=Awake" in shell("dumpsys", "power"), "Wake the emulator first")
    version = shell("getprop", "ro.build.version.sdk")
    if reboot:
        require(version == "36" and twice, "Use --reboot with --twice on API 36")
    if offline or retry_offline:
        require(version == "36" and connected(), "Use an online API 36 emulator")
        require(shell("settings", "get", "global", "airplane_mode_on") == "0", "Airplane mode")
    if idle_seconds:
        require(version == "36" and connected() and sleep_screen, "Use an online API 36 emulator with --screen-off")
        require(shell("cmd", "deviceidle", "get", "force") == "false" and
                shell("cmd", "deviceidle", "get", "deep") == "ACTIVE" and
                shell("cmd", "deviceidle", "get", "charging") == "true",
                "Use an awake, charging emulator with ordinary idle settings")
    own_app, own_cal, power = False, None, False
    wifi = None
    restored_at = None
    try:
        insert(CAL + LOCAL, account_name="s:" + ACCOUNT, account_type="s:LOCAL",
               ownerAccount="s:" + ACCOUNT, name="s:" + NAME, calendar_displayName="s:" + NAME,
               calendar_access_level="i:700", calendar_color="i:-15941121", visible="i:1",
               sync_events="i:1", calendar_timezone="s:America/New_York")
        own_cal = require(fixture(), "Missing temporary calendar")
        require("Success" in adb("install", "--no-streaming", "-t", apk), "Installation failed")
        own_app = True
        if restore_access:
            shell("run-as", APP, "mkdir", "-p", "files")
            shell("run-as", APP, "touch", "files/regrant")
        if grouped:
            shell("run-as", APP, "mkdir", "-p", "files")
            shell("run-as", APP, "touch", "files/grouped")
        if late_schedule or busy:
            shell("run-as", APP, "mkdir", "-p", "files")
            shell("run-as", APP, "touch", "files/service-busy" if busy else "files/late-schedule")
        shell("pm", "grant", APP, "android.permission.READ_CALENDAR")
        shell("am", "start", "-W", "-n", APP + "/dev.airframe.MainActivity")
        wait_line("scan busy=false", 35)
        time.sleep(4)
        permission = restore_read_access() if restore_access else None
        times = [int(value) for value in read("departures").splitlines()]
        shell("input", "keyevent", "KEYCODE_HOME")
        time.sleep(2)
        initial_pid = require(process(), "Initial process exited prematurely")
        first = booking(own_cal, "413", times[0])
        booking(own_cal, "413", times[0], "\u00a0" if typography else " ")
        warm, pid, _ = wait_line("account=1 queued=0 verified=1", 100)
        require(pid == initial_pid, "Process changed during observer test")
        print("Background observer verified. Waiting for Android to start a new process.", flush=True)
        time.sleep(3)
        shell("am", "kill", APP)
        time.sleep(2)
        require(not process(), "App still running after background kill")
        if sleep_screen:
            shell("input", "keyevent", "KEYCODE_SLEEP")
            power = True
            time.sleep(2)
            require(screen_off(), "Screen did not go to sleep")
        require(not process(), "App restarted before insertion")
        def disconnect():
            nonlocal wifi
            setting = shell("settings", "get", "global", "wifi_on")
            require(setting in ("0", "1"), "Check emulator Wi-Fi settings")
            wifi = setting
            shell("cmd", "connectivity", "airplane-mode", "enable")
            shell("svc", "wifi", "disable")
            time.sleep(4)
            require(not connected() and not process(), "Isolation failed")

        if offline:
            disconnect()
        if interrupt_save:
            shell("run-as", APP, "touch", "files/interrupt-save")
        idle_start = idle_end = None
        # AOSP emulators commonly ship with deep idle disabled. Scope any
        # change to this booking and restore both the mode and its switch.
        prior_deep = shell("cmd", "deviceidle", "enabled", "deep") if idle_seconds else None
        if idle_seconds:
            require(prior_deep in ("0", "1"), "Unsupported emulator idle settings")
        try:
            if idle_seconds:
                # Force an OS power state, never an application or a job.
                # The trigger must survive both the cold process and Doze.
                if prior_deep == "0":
                    shell("cmd", "deviceidle", "enable", "deep")
                shell("cmd", "deviceidle", "force-idle", "deep")
                require(screen_off() and shell("cmd", "deviceidle", "get", "deep") == "IDLE" and
                        not process(), "Could not start a cold deep idle test")
                idle_start = int(shell("date", "+%s%3N"))
            joiner = "\u202f" if typography else " "
            second = itinerary(own_cal, times, joiner) if grouped else booking(own_cal, "416", times[1], joiner)
            require(not process(), "Not a cold test")
            if idle_seconds:
                print(f"Booking reached the system calendar. Holding deep idle for {idle_seconds}s.", flush=True)
                time.sleep(idle_seconds)
                require(screen_off() and shell("cmd", "deviceidle", "get", "deep") == "IDLE",
                        "Idle state changed before release")
                idle_end = int(shell("date", "+%s%3N"))
        finally:
            if idle_seconds:
                check_emulator()
                try:
                    shell("cmd", "deviceidle", "unforce")
                finally:
                    if prior_deep == "0":
                        shell("cmd", "deviceidle", "disable", "deep")
                require(shell("cmd", "deviceidle", "enabled", "deep") == prior_deep and
                        shell("cmd", "deviceidle", "get", "force") == "false" and
                        shell("cmd", "deviceidle", "get", "deep") == "ACTIVE",
                        "Could not restore emulator idle state")
                print("Normal scheduling restored. No app launch or job dispatch.", flush=True)
        if offline:
            print("Booking inserted offline. Letting the calendar change become due.", flush=True)
            time.sleep(68)
            require(not connected() and not process(), "Booking woke an offline process")
            require("lookup 416" not in read("trial.log"), "Unexpected offline lookup")
            restored_at = int(shell("date", "+%s%3N"))
            restore(wifi)
            wifi = None
            print("Connectivity restored. Waiting for an unattended import.", flush=True)
        if late_schedule or busy:
            missing, first_query_pid, _ = wait_line("busy 416" if busy else "unavailable 416", timeout * 60, 5)
            require(initial_pid != first_query_pid, "First query did not start cold")
            wait_line("eligible ", 30)
            time.sleep(6)
            require(pending_timetable(), "No imminent schedule retry registered")
            shell("am", "kill", APP)
            time.sleep(2)
            require(not process(), "Worker still running after the empty timetable")
            print(("Service busy." if busy else "Timetable empty.") +
                  " Registered a retry and stopped the process.", flush=True)
            if empty_twice:
                shell("run-as", APP, "touch", "files/late-schedule")
                _, retry_pid, _ = wait_line("unavailable 416", timeout * 60, 5, 2)
                require(retry_pid not in (initial_pid, first_query_pid), "Expected a cold second search")
                time.sleep(6)
                require(pending_timetable(), "No second retry registered")
                shell("am", "kill", APP)
                time.sleep(2)
                require(not process(), "Worker still running after second empty response")
                print("Second timetable empty. Waiting for the last targeted check.", flush=True)
            if retry_offline:
                disconnected_at = int(shell("date", "+%s%3N"))
                disconnect()
                print("Holding the emulator offline through the requested retry interval.", flush=True)
                time.sleep(23 * 60)
                require(not connected() and read("trial.log").count("lookup 416") == 1, "Unexpected offline search")
                if sleep_screen:
                    require(screen_off(), "Emulator woke during network loss")
                # Rule out an in-memory network observer importing the booking.
                if process():
                    shell("am", "kill", APP)
                    time.sleep(3)
                require(not process(), "Unexpected process before reconnecting")
                restored_at = int(shell("date", "+%s%3N"))
                restore(wifi)
                wifi = None
                print("Reconnected without opening Airframe. Waiting for the booking.", flush=True)
        if interrupt_save:
            accepted, interrupted_pid, _ = wait_line("accepted-no-reply 416", timeout * 60, 5)
            require(interrupted_pid != initial_pid, "Interrupted app should be a new process")
            print("Lost client after the server saved the booking. Waiting for automatic recovery.", flush=True)
        count = 3 if grouped else 2
        cold, new_pid, _ = wait_line(f"account={count} queued=0 verified={count}", timeout * 60, 15)
        require(pid != new_pid, "No evidence of a second process")
        if sleep_screen:
            require(screen_off(), "Emulator woke before the readback check")
        third_time = None
        if twice:
            # The first change may have shared a batch with the warm event.
            # Wait for the worker to finish and require an independent third
            # process after a new provider change, with no foreground launch.
            print("First cold import verified. Checking a second cold booking.", flush=True)
            time.sleep(6)
            shell("am", "kill", APP)
            time.sleep(2)
            require(not process(), "Worker process still in use")
            if reboot:
                print("Restarting the isolated Android emulator before the next booking.", flush=True)
                restart_emulator(own_cal)
                if sleep_screen and not screen_off():
                    shell("input", "keyevent", "KEYCODE_SLEEP")
                    time.sleep(2)
                    require(screen_off(), "Screen did not sleep after reboot")
            if grouped:
                # A second calendar copy may arrive with the next change.
                # The first booking must survive it without another lookup.
                itinerary(own_cal, times, " ")
            third = booking(own_cal, "419" if grouped else "418", times[count], "\u2011" if typography else " ")
            require(not process(), "Third test did not begin cold")
            after, last_pid, _ = wait_line(f"account={count+1} queued=0 verified={count+1}", timeout * 60, 10)
            require(last_pid not in (pid, new_pid), "No evidence of a third process")
            third_time = int(after) - third
            if sleep_screen:
                require(screen_off(), "Emulator woke before the final check")
        log = read("trial.log")
        numbers = ("413", "416", "418") if twice else ("413", "416")
        # A foreground scan would update the check time. Require the actual
        # account confirmation to survive the next cold start unchanged.
        trials = [(pid, first, warm), (new_pid, second, cold)]
        if grouped:
            numbers = ("413", "416", "418", "419") if twice else ("413", "416", "418")
            trials.append((new_pid, second, cold))
            require(f"{new_pid} one event two legs" in log, "Two confirmed legs need one provider id")
            if twice:
                require(f"{last_pid} one event two legs" in log, "Connection lost on restart")
        if twice:
            trials.append((last_pid, third, after))
        for i, num in enumerate(numbers):
            proc, inserted, verified = trials[i]
            matches = re.findall(r"^\d+ (\d+) account=\d+ queued=\d+ verified=\d+ "
                                 rf"latest={num} confirmed=(\d+)$", log, re.M)
            if grouped:
                matches = re.findall(rf"^\d+ (\d+) receipt {num} at=(\d+)$", log, re.M)
            stamps = {int(at) for p, at in matches}
            require(len(stamps) == 1 and inserted <= next(iter(stamps)) <= int(verified),
                    "Incorrect saved confirmation time")
            processes = {p for p, at in matches}
            require(proc in processes, "Missing Calendar activity")
            future_trials = trials[i+1:] if grouped else trials[i+1:i+2]
            for future, _, _ in future_trials:
                require(future in processes, "Calendar activity lost on restart")
            require(log.count("save " + num) == 1, "Missing or duplicate save")
            queries = (3 if empty_twice else 2) if num == "416" and (late_schedule or busy) else 1
            require(log.count("lookup " + num) == queries, "Missing or duplicate search")
        require(log.count("readback " + str(len(numbers))) > 0, "No verified readback")
        result = dict(api=int(version), service="loopback", calendar="Android CalendarContract",
                      background_ms=int(warm)-first, cold_ms=int(cold)-second,
                      new_process=True, screen_asleep_at_both_checks=sleep_screen,
                      inserted=3+int(twice)*(2 if grouped else 1), writes=len(numbers), verified=len(numbers),
                      restored_import_times=count if twice else 1, alerts=False, calendar_access="read only")
        if permission is not None:
            require(permission["pending_after_restore"] == 1, "No calendar change worker after access returned")
            result["permission_recovery"] = permission
        if grouped:
            result["itinerary"] = dict(provider_events=1, duplicate_events=int(twice), confirmed=2, same_provider_id=True,
                                       routes=["JFK-LHR", "LHR-CDG"], duplicate_saves=0)
        if idle_seconds:
            require(idle_start <= second <= idle_end and idle_end-second >= idle_seconds*1000-100,
                    "Deep idle duration changed")
            result["deep_idle"] = dict(
                at_insert=True, at_release=True, originally_enabled=prior_deep == "1", restored=True,
                requested_seconds=idle_seconds, held_after_event_ms=idle_end-second,
                verified_during_idle=int(cold) < idle_end,
                verified_relative_to_release_ms=int(cold)-idle_end)
        if typography:
            result["title_separators"] = ["space", "U+00A0", "U+202F"] + (["U+2011"] if twice else [])
        if late_schedule or busy:
            searches = [int(x) for x in re.findall(r"^(\d+) \d+ lookup 416$", log, re.M)]
            require(len(searches) == (3 if empty_twice else 2) and searches[0] <= int(missing) < searches[1],
                    "Missing flight should be found on a later scan")
            retry_ms = searches[1] - searches[0]
            # The application compares scan starts. Exclude up to ten
            # seconds of startup and provider reads before the first lookup.
            require(retry_ms >= (150_000 if busy else 12 * 60_000 - 10_000), "Search repeated before the next interval")
            require(int(cold) < times[1], "Missed the scheduled departure")
            require(new_pid != first_query_pid, "Retry did not start cold")
            if empty_twice:
                require(new_pid != retry_pid, "Second retry did not start cold")
                require(searches[2]-searches[1] >= 12 * 60_000-10_000, "Premature last attempt")
                result["second_retry_ms"] = searches[2]-searches[1]
            require(not pending_timetable(), "Timetable check survived successful import")
            result.update(retry_registered=True, retry_new_process=True,
                          timetable_wakes=log.count("timetable wake"), pending_wake_after_import=False,
                          empty_schedule_ms=int(missing)-second, next_search_ms=retry_ms,
                          confirmed_before_departure_ms=times[1]-int(cold))
            if busy:
                result["service_unavailable_ms"] = result.pop("empty_schedule_ms")
                result["retry_after_ms"] = 150_000
        if interrupt_save:
            require(interrupted_pid != new_pid, "Process did not exit before the reply")
            require(log.count("accepted-no-reply 416") == 1, "Expected one interruption")
            require(f"{interrupted_pid} save 416" in log, "Missing original attempt")
            require(f"{new_pid} readback 2" in log, "No account read from the recovered process")
            require(second <= int(accepted) < int(cold), "Unexpected interruption time")
            result.update(accepted_before_exit_ms=int(accepted)-second,
                          verified_after_exit_ms=int(cold)-int(accepted),
                          recovered_in_new_process=True, duplicate_writes=0)
        if restored_at is not None:
            require(int(cold) > restored_at, "Cold import should follow network recovery")
            result["offline_ms"] = restored_at - (disconnected_at if retry_offline else second)
            if retry_offline:
                result["offline_after_empty"] = True
            result["after_reconnect_ms"] = int(cold) - restored_at
            result["network_restored"] = True
        if reboot:
            result["reboot_before_second_cold"] = True
        if third_time is not None:
            require(third_time > 0, "Invalid second timing")
            result["second_cold_ms"] = third_time
        require(0 <= result["background_ms"] and 0 <= result["cold_ms"], "Clock changed")
        return result
    finally:
        check_emulator()
        # Restore each resource even if another cleanup fails.
        try:
            try:
                if wifi is not None:
                    restore(wifi)
            finally:
                if power:
                    shell("input", "keyevent", "KEYCODE_WAKEUP")
        finally:
            try:
                if own_app:
                    require("Success" in adb("uninstall", APP), "Test app cleanup failed")
                    require(not available(), "Test app retained")
            finally:
                if own_cal and fixture() == own_cal:
                    require(not shell("content", "delete", "--uri", CAL + "/" + own_cal + LOCAL),
                            "Fixture removal failed")
                    require(fixture() is None, "Calendar retained")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--timeout", type=int, default=60, help="cold wait in minutes")
    parser.add_argument("--screen-off", action="store_true", help="sleep an unlocked test emulator")
    parser.add_argument("--offline", action="store_true", help="insert offline on API 36 and restore connectivity")
    parser.add_argument("--idle-seconds", type=int, default=0,
                        help="hold deep Doze on API 36 for 90 to 2700 seconds after inserting the cold booking")
    parser.add_argument("--restore-access", action="store_true",
                        help="revoke calendar access, reopen while denied, then grant it without another restart")
    parser.add_argument("--grouped", action="store_true",
                        help="one calendar event with two connecting flights and local departure times")
    parser.add_argument("--typography", action="store_true",
                        help="test calendar titles with nonbreaking spaces and hyphens")
    parser.add_argument("--interrupt-save", action="store_true",
                        help="end the test process after the simulated service saves the first cold booking")
    parser.add_argument("--service-busy", action="store_true",
                        help="first cold lookup gets HTTP 503 with a Retry-After of 150 seconds")
    parser.add_argument("--late-schedule", action="store_true",
                        help="return an empty timetable on the first cold lookup for a flight two hours away")
    stress = parser.add_mutually_exclusive_group()
    stress.add_argument("--empty-twice", action="store_true",
                        help="also return an empty result on the first scheduled retry")
    stress.add_argument("--retry-offline", action="store_true",
                        help="disconnect a disposable API 36 emulator during the retry window")
    parser.add_argument("--twice", action="store_true", help="also require a second cold import")
    parser.add_argument("--reboot", action="store_true",
                        help="reboot the disposable API 36 emulator before the second cold import")
    parser.add_argument("--report", type=Path, help="new JSON report path")
    args = parser.parse_args()
    check_emulator()
    if args.idle_seconds:
        require(90 <= args.idle_seconds <= 2700 and args.screen_off and
                not any((args.offline, args.late_schedule, args.service_busy, args.interrupt_save, args.reboot)),
                "Run deep idle separately with --screen-off --idle-seconds 90..2700")
    if args.grouped:
        require(not any((args.late_schedule, args.service_busy, args.interrupt_save)),
                "Use a separate run for interrupted saves or unavailable timetables")
    if args.empty_twice or args.retry_offline:
        require(args.late_schedule and not args.offline, "Use a late schedule with an online first lookup")
    require(sum([args.interrupt_save, args.late_schedule, args.service_busy]) <= 1,
            "Run these interruptions separately")
    require(15 <= args.timeout <= 240, "Use 15 to 240 minutes")
    require(not args.report or not args.report.exists(), "Choose a fresh report path")
    with tempfile.TemporaryDirectory(prefix="calendar-test-") as temp:
        data = execute(build(Path(temp)), args.timeout, args.screen_off, args.twice, args.offline,
                       args.reboot, args.interrupt_save, args.late_schedule, args.empty_twice, args.retry_offline,
                       args.service_busy, args.typography, args.idle_seconds, args.grouped, args.restore_access)
    data["cleaned"] = True
    result = json.dumps(data, indent=2)
    print(result)
    if args.report:
        with args.report.open("x") as stream:
            stream.write(result + "\n")


if __name__ == "__main__":
    main()
