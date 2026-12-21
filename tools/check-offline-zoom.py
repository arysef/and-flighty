#!/usr/bin/env python3
"""Run the signed zoom test cold and offline on an isolated, online Android 16 emulator.

Select a disposable portrait emulator with ANDROID_SERIAL and open the installed
signed release in sample mode on My Flights. The test temporarily disconnects
the emulator and restores its Wi-Fi and airplane settings in a finally block.
"""
import argparse
import json
import os
from pathlib import Path
import re
import runpy
import signal
import time


def verify_interrupted_drag(harness, top, restore):
    """Compare an offline drag to the same press held during reconnection."""
    require, shell, home = (harness[k] for k in ('require', 'shell', 'home'))
    sample = harness['sample']
    require(home(recenter=True) == top, 'Recenter the preview before switching networks')
    (w, h), initial, title = sample(top)
    x, start = round(w*.454), round(h*.272)
    mid, end = start - round(h*.082), start - round(h*.164)
    require(start < top - .07*h, 'Map too small for the test')

    def diff(a, b):
        require(len(a) == len(b), 'Screen dimensions changed')
        return round(sum(abs(x-y) for x, y in zip(a, b))/len(a), 3)

    def drag(during=None):
        try:
            # Deliver a drag over several input frames. A single MOVE
            # immediately after DOWN can leave a different intermediate
            # position on the screen before either network change starts.
            # End the approach slowly so the held point is reproducible.
            path = (start - (start - mid) // 3, (start + mid) // 2, mid + 16, mid + 1, mid)
            move = '; '.join(f'sleep .041; input motionevent MOVE {x} {y}' for y in path)
            shell(f'input tap {x} {start}; sleep .078; input motionevent DOWN {x} {start}; {move}')
            time.sleep(.81)
            half = sample(top)
            if during is not None:
                during()
            held = sample(top)
            shell(f'input motionevent MOVE {x} {end}')
        finally:
            shell(f'input motionevent UP {x} {end}')
        time.sleep(.97)
        require(home() == top, 'List moved or full map opened during a drag')
        return half, held, sample(top)

    before, _, control = drag()
    require(home(recenter=True) == top, 'Could not restore sample view')
    half, held, after = drag(restore)
    result = dict(first_move=diff(initial, before[1]), second_move=diff(before[1], control[1]),
                  halfway_difference=diff(before[1], half[1]), drift_while_held=diff(half[1], held[1]),
                  final_difference=diff(control[1], after[1]),
                  list_drift=max(diff(title, row[2]) for row in (before, control, half, held, after)))
    require(min(result['first_move'], result['second_move']) > 5 and
            max(result[k] for k in ('halfway_difference', 'drift_while_held',
                                   'final_difference', 'list_drift')) < 4,
            f'Reconnection changed the gesture {result}')
    require(home(recenter=True) == top, 'Could not recenter after test')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    args = parser.parse_args()
    os.umask(0o077)
    harness = runpy.run_path(str(Path(__file__).with_name('check-signed-zoom.py')))
    require, shell, pkg = (harness[name] for name in ('require', 'shell', 'PACKAGE'))
    digest, top = harness['verify'](args.apk)
    require(shell('getprop ro.build.version.sdk') == '36', 'Use API 36')
    require(shell('settings get global airplane_mode_on') == '0', 'Start with airplane mode off')
    wifi = shell('settings get global wifi_on')
    require(wifi in {'0', '1'}, 'Cannot restore original Wi-Fi setting')

    def badge():
        return any(node.get('package') == pkg and node.get('text') == 'Offline'
                   for node in harness['screen_tree']().iter('node'))

    def wait_for_network(online):
        for _ in range(22):
            info = shell("dumpsys connectivity | grep 'Active default network:'")
            ready = re.fullmatch(r"Active default network: [0-9]+", info)
            if online:
                if (ready and shell('settings get global wifi_on') == wifi
                        and shell('settings get global airplane_mode_on') == '0'):
                    return
            elif (info == 'Active default network: none'
                    and shell('settings get global wifi_on') == '0'
                    and shell('settings get global airplane_mode_on') == '1'):
                return
            time.sleep(1)
        raise RuntimeError('Network state did not settle on emulator')

    def stop(_signum, _frame):
        raise KeyboardInterrupt()

    def reconnect():
        shell('cmd connectivity airplane-mode disable')
        shell('svc wifi ' + ('enable' if wifi == '1' else 'disable'))
        wait_for_network(True)

    def reconnect_during_drag():
        wait_for_network(False)
        require(badge(), 'Offline badge missing before reconnection')
        reconnect()
        require(not badge(), 'Offline badge remained while holding the second press')

    wait_for_network(True)
    require(not badge(), 'Sample app began offline')
    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGHUP, stop)
    try:
        shell('am force-stop ' + pkg)
        shell('cmd connectivity airplane-mode enable')
        shell('svc wifi disable')
        wait_for_network(False)
        shell('am start -W -n ' + pkg + '/dev.airframe.MainActivity')
        time.sleep(2.5)
        require(harness['home'](recenter=True) == top, 'Sheet changed after restart')
        require(badge(), 'No offline indicator after restart')
        size, visual = harness['verify_gestures'](top)
        report = dict(apk=args.apk.name, sha256=digest, api=36, size=size, timing=[],
                      mean_rgb_differences=visual,
                      interruptions=harness['verify_interruptions'](size, top),
                      after_pull=harness['verify_lowered'](size, top),
                      rotation=harness['verify_rotation'](size, top))
        wait_for_network(False)
        require(badge(), 'Lost offline indication during gestures')
        report['reconnect_during_drag'] = verify_interrupted_drag(harness, top, reconnect_during_drag)
    finally:
        reconnect()
    require(not badge(), 'Offline indicator remained after reconnection')
    require(harness['home']() == top, 'Map did not return to My Flights')
    report['offline'] = dict(cold_launch=True, no_default_network=True, badge=True,
                             wifi_restored=True, reconnected=True, badge_cleared=True)
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
