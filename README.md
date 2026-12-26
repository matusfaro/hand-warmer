# Hand Warmer

All three workloads start selected. Tap any mode to toggle it, then hold the
circular button to warm. Slide a
finger to either side while holding to lock warming on. Tap the circle again to
stop. Leaving the app stops both held and locked warming. Android manages the
hardware temperature.

- **CPU** starts a foreground worker for each core Android reports.
- **Memory** repeatedly copies and updates a 16 MiB working set.
- **Network** transfers packets over on-device loopback.

The graphs show the app process's share of total CPU capacity, its RAM copy
rate, and its network receive rate. The phone diagram colors the inside and
outer edge separately using the CPU hotspot and skin sensors. Tap it to
choose the sensor that controls the flame. The default CPU hotspot is the
hottest readable CPU thermal zone. If direct readings are unavailable, the
app uses Android's processor diagnostic when available. The app samples
four times per second while visible, including when idle.

## Build and install

Use Android SDK 36 and JDK 17 or later. The app supports Android 10 and newer.

```sh
./gradlew assembleDebug
adb devices -l
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug build can read additional sensors from Android's thermal diagnostics
after an explicit development permission grant. It uses the standard battery
reading if it cannot read a processor temperature.

```sh
adb -s DEVICE_SERIAL shell pm grant io.matus.handwarmer android.permission.DUMP
```

## Website and license

See [Hand Warmer](https://matusfaro.github.io/hand-warmer/) for screenshots.
Copyright © 2026 Matus Faro. The app is available under the [MIT License](LICENSE).
