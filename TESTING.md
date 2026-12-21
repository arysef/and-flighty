# Testing Airframe

Use the [build prerequisites](README.md#build-and-run). The app and tests use the checked-in map tables and indexes. A clean checkout needs no personal session, signing files or travel history.

## Local checks

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
```

This builds both debug APKs and runs the JVM tests and Android Lint. It does not launch the emulator suite. Gradle writes reports to `app/build/reports/`.

The [JVM tests](app/src/test) exercise flight data, schedule changes, offline storage, calendar matching and map geometry. Preserve LF line endings in the airport tables. After editing `terminals.tsv` or `runways.tsv`, run `python3 tools/airport_index.py` and commit the updated tables and indexes together.

## Android tests

Use a disposable Android 16 emulator with a fresh sample profile, network access and system animations enabled. Some tests change calendar entries, permissions or network state. Keep these tests off personal phones. The service fixtures use local loopback connections.

Choose the emulator serial from `adb devices`. Replace the example serial if needed.

```sh
export ANDROID_SERIAL=emulator-5554
adb install -t -r app/build/outputs/apk/debug/app-debug.apk
adb install -t -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
runner=dev.airframe.personal.debug.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -r "$runner"
```

The [device suite](app/src/androidTest) covers navigation, trip management, maps, widgets and accessibility. Some scenarios require explicit options. Run these checks separately on the same test emulator.

```sh
./tools/check-offline.sh
./tools/check-location.sh
adb shell am instrument -w -e realtime yes -e class dev.airframe.RealtimeTripDeviceTest "$runner"
```

## Calendar and motion checks

- [Calendar import](tools/check-calendar.py) builds a disposable test app and uses a synthetic account with the real Android calendar provider. Run `python3 tools/check-calendar.py --help` to select a scenario. Allow time for Android to schedule the background work.
- [Signed map gestures](tools/check-signed-zoom.py) expects the exact signed APK installed on a portrait emulator. Open **My Flights** with sample trips and the sheet at its original height. Run `python3 tools/check-signed-zoom.py artifacts/Airframe-0.3.32.apk` with the path to your build.
- [Motion analysis](tools/check-zoom-motion.py) uses recordings from repeatable sample gestures. Install NumPy and OpenCV in a virtual environment and make FFmpeg available on your path. Keep recordings and reports in the ignored `artifacts/` directory.

Simulated updates verify how the client handles changes. End-to-end notification timing also depends on upstream data, network access and Android background scheduling.
