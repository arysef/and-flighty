#!/bin/sh
# Run after installing the debug APK and its test APK on an isolated, online API 36 emulator.
set -eu
case "${ANDROID_SERIAL:-}" in
    emulator-*) ;;
    *) echo "Select an isolated API 36 emulator using ANDROID_SERIAL" >&2; exit 1 ;;
esac
[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ]
[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36 ]
[ "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 0 ]
wifi=$(adb shell settings get global wifi_on | tr -d '\r')
case "$wifi" in 0|1) ;; *) exit 1 ;; esac
pkg=dev.airframe.personal.debug
check_stage() {
    result=$(adb shell am instrument -w -e coldStart "$1" -e class dev.airframe.OfflineTripDeviceTest \
        "$pkg.test/androidx.test.runner.AndroidJUnitRunner")
    printf '%s\n' "$result"
    printf '%s\n' "$result" | grep -Fq 'OK (2 tests)'
}
restore() {
    adb shell cmd connectivity airplane-mode disable
    if [ "$wifi" = 1 ]; then adb shell svc wifi enable; else adb shell svc wifi disable; fi
    tries=15
    while [ "$tries" -gt 0 ]; do
        if adb shell dumpsys connectivity | grep -E 'Active default network: [0-9]+'; then
            [ "$(adb shell settings get global wifi_on | tr -d '\r')" = "$wifi" ] && return
        fi
        sleep 1
        tries=$((tries-1))
    done
    echo "Verify emulator connectivity" >&2
    exit 1
}
adb shell dumpsys connectivity | grep -E 'Active default network: [0-9]+'
check_stage write
adb shell am force-stop "$pkg"
trap restore EXIT
trap 'exit 1' INT TERM
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
sleep 2
check_stage read
