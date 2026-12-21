# and-flighty

Flighty client for Android, works best with a Flighty Pro subscription

**Airframe** is an unofficial Android client built with Kotlin and Jetpack Compose. It runs on Android 9 and newer. You can explore the app with sample trips, keep a local flight log, or connect an existing Flighty session.

**Using your Flighty account?** Read [Connect Flighty](#connect-flighty) before building. Live sync requires a session token even if you already have Flighty Pro.

## Try it

A new install opens **Sample trips**. Open an active flight, pull the flight sheet down to reveal the globe, then pinch or double-tap and drag to zoom. Select an airport to see the terminal and any mapped gate. Open **Passport** to explore routes, aircraft and travel statistics by year.

To start a local log, go to **Settings → Library → My trips**. Add a flight manually or choose **Import Flighty CSV** and preview the [sample history](examples/sample-history.csv). The sample library stays separate from your own trips.

## Build and run

Use JDK 17, Android SDK Platform 36, Build Tools 35.0.0 and Android SDK Platform-Tools. Set `ANDROID_HOME` to your SDK directory and put `platform-tools` on your path. Open the project in Android Studio or run the included Gradle wrapper.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug package is `dev.airframe.personal.debug`. It can coexist with the signed app. The offline maps, airport tables and artwork ship in the repository. Building the app requires no account, API key, Python setup or separate server.

For a personal release, run `./tools/build-personal.sh` with OpenSSL, JDK `keytool` and `shasum` on your path. The script writes a versioned APK and checksum to `artifacts/`. The release package is `dev.airframe.personal`.

**Keep your signing key.** On the first run the script creates `.local/airframe.p12` and `.local/key.pass`. Back up both securely. To update an existing installation from a fresh checkout, restore the original pair before building. A newly generated key cannot update that installation.

## Connect Flighty

### Where the session token came from

For the original Android setup, the account owner reported finding their own session token in the diagnostic logs exported from Flighty on their iPhone. That setup used Flighty 4.12.4. Other versions may omit or redact the token. Airframe cannot issue a token, sign in through iCloud or import a log archive.

Treat the token and the entire diagnostic archive as private. The session can read and change trips on your account. Keep both out of Git, issue reports, chats and screenshots. Never enter an Apple password, device passcode or purchase receipt in Airframe.

### Connect and check your trips

1. On Android, open **Airframe** while online. From **My Flights**, tap **Sample trips** to open Settings.
2. Scroll to **Library**, select **My trips**, then tap **Connect Flighty**.
3. Enter your own authorized token in **Flighty session token**. Leave **Flighty user ID (optional)** blank unless Airframe asks for the matching ID.
4. Tap **Connect Flighty**. After **Flighty connected** appears, check a known trip in **My Flights** or **Passport** before editing anything. Synced changes also affect your other devices.

If you don't have a token, you can still [use a local log or import a CSV](#try-it). A CSV is a snapshot and won't sync changes with Flighty.

If your session expires, open **Settings → Library → My trips → Flighty connected**, enter a new authorized token for the same account and tap **Renew connection**. Airframe cannot renew a session automatically.

## Connected features

Live account testing used Flighty Pro. Airframe displays the subscription status reported by Flighty. Which data and actions the service makes available to a free account remains unverified.

- **My Flights and Friends** use the connected account for schedules, predictions and shared flights. Edits to synced trips can change your account across devices. The app queues changes locally and reports unresolved saves in Settings.
- **Calendar Sync** can import bookings from a calendar visible on Android, including Google Calendar. Select **Import Flights**, choose the source, review the preview and tap **Start import**. Leave export and deletion sync off for read-only calendar access. Airframe does not read your inbox.
- **Alerts** cover changes such as flight status, gates, bags and incoming aircraft. Enable notifications and **Timing and status** for the flights you follow. Background checks request a 15-minute interval and Android can defer them. Takeoff alerts can arrive late or be missed. There is no push relay. **Track on lock screen** starts a temporary live progress notification.
- **Maps** work offline with saved trips. Optional imagery, aircraft observations, weather and route lookups use external providers. Positions, routes and gate locations can be estimates. Confirm operational changes with the airline.

The app encrypts the local library and session using Android Keystore. Android backup is disabled. Export important local trips before uninstalling or clearing app data.

## Project guide

- [Testing](TESTING.md) covers JVM checks, Android Lint, emulator tests and optional calendar and motion checks.
- [Data and software credits](THIRD_PARTY.md) lists sources, attribution, usage terms and instructions for regenerating map data.
- [Airline artwork](AIRLINES.md) and [check-in destinations](CHECK-IN.md) document the bundled carrier resources.

The Android sources live in [app/src/main](app/src/main). Start with [AirApp.kt](app/src/main/java/dev/airframe/AirApp.kt) for navigation, [Repository.kt](app/src/main/java/dev/airframe/Repository.kt) for state and background work, and [FlightService.kt](app/src/main/java/dev/airframe/FlightService.kt) for the service client.

Airframe is an independent project with no affiliation with Flighty or the airlines.
