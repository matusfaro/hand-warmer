# Hand Warmer

Hold the circular button to run the selected Android workload. Releasing the
button, sliding off it, or leaving the app stops the workload. There is no timed
session. Android's own thermal management controls the hardware.

- **CPU** runs a foreground worker per core Android reports.
- **Memory** repeatedly copies and updates a 16 MiB working set.
- **Network** transfers packets over loopback by default. In **Network settings**,
  enter an HTTP or HTTPS file URL on a server you control to download over
  Wi-Fi instead. The app discards the downloaded bytes and repeats the download
  while held.

The live graphs show the app process's share of total CPU capacity, its RAM
copy rate, and its network receive rate. The battery reading comes from Android.

## Build and install

Use Android SDK 36 and JDK 17 or later. The app supports Android 10 and newer.

```sh
./gradlew assembleDebug
adb devices -l
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```
