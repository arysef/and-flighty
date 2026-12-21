#!/bin/sh
# Disposable GPS-enabled API 36 AVD only. Use AFTER installing the debug and test APKs.
# Sets a simulated fix near JFK. The target has to start without location access.
set -eu
case "${ANDROID_SERIAL:-}" in emulator-*) ;; *) echo "Select a disposable emulator" >&2; exit 1 ;; esac
pkg=dev.airframe.personal.debug
[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ]
[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36 ]
[ "$(adb shell cmd location is-location-enabled | tr -d '\r')" = true ]
adb shell dumpsys package "$pkg" | grep -q 'android.permission.ACCESS_FINE_LOCATION: granted=false'
adb shell dumpsys package "$pkg" | grep -q 'android.permission.ACCESS_COARSE_LOCATION: granted=false'
cleanup(){
    adb shell pm revoke "$pkg" android.permission.ACCESS_FINE_LOCATION || :
    adb shell pm revoke "$pkg" android.permission.ACCESS_COARSE_LOCATION || :
}
trap cleanup EXIT
trap 'exit 1' INT TERM
adb shell pm grant "$pkg" android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant "$pkg" android.permission.ACCESS_FINE_LOCATION
adb emu geo fix -73.782 40.649 4 10 | grep 'OK'
output=$(adb shell am instrument -w -e fieldLocation JFK -e render "${RENDER:-no}" \
    -e class dev.airframe.MotionDeviceTest#locationOnAnAirportMapIsExplicitTemporaryAndBoundToTheField \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner")
printf '%s\n' "$output"
printf '%s\n' "$output" | grep -Fq 'OK (1 test)'
