# OpenHC v302 USBALT Test 1

Historical notes for the maintainer's local test1. This APK is not distributed
here. The public installation preview cannot run the connection tests below.

Base tag: `v-0.3.2-android4-v302`

Base commit: `17553db25dfe681325bbc16d63c6e88e1e5626ca`

This is a locally signed experimental build, not an official upstream release.
No firmware flashing, root, or vehicle-system changes are included.

## Scope

- Android below API 21: call `USBDEVFS_SETINTERFACE` on the descriptor owned by
  `UsbDeviceConnection`, through `libopenhc_usbalt.so`. Do not close that descriptor.
- Resolve real interface and alternate-setting numbers from raw USB descriptors.
  Match endpoint identities; reject missing or ambiguous settings instead of
  assuming that an interface index is an alternate-setting number.
- No additional SET_INTERFACE control transfer after successful ioctl. Report
  negative errno and fail activation when ioctl fails. Only unavailable JNI
  falls back to the legacy control transfer, with an explicit warning.
- Android API 21 and later retain the framework `setInterface()` path.
- Close TCP sockets using concrete Socket/ServerSocket overloads, without casting
  them to Closeable on Android 4.x.
- Include wired setup, USBALT results, protocol milestones and traffic counters
  in the existing diagnostic-log export. Do not log payloads or identity secrets.
- Package native libraries for armeabi-v7a, arm64-v8a, x86, x86_64. Use NDK r23c;
  32-bit builds support API 16, while 64-bit Android starts at API 21.
- Extract native libraries at installation for old Android.

Original retry thresholds, NTB limits, protocol identity, and wireless behavior
are unchanged. This build does not claim to fix hotspot or Wi-Fi Direct failures.

## Installation and Testing

Application label: `OpenHC USB Test`

Application ID: `io.github.gcbond.openhc.usbalt`

Version name: `0.3.2-android4-usbalt-test1` (version code 302, minSdk 16).

The separate application ID allows the original application to remain installed.
It does not migrate the original application's settings, pairing database, USB
defaults, or VPN consent. Before testing, stop the original OpenHC application
and disable its automatic connection triggers, so both builds do not compete.

1. Test only while parked. Install the APK and open OpenHC USB Test.
2. Grant microphone, VPN and USB permissions as requested. Check display and
   audio settings because the test application has fresh preferences.
3. Disconnect the phone's USB cable, wait at least five seconds, start a wired
   connection, then reconnect a known working data cable to the CarPlay USB port.
4. Export diagnostic logs immediately after success or failure. The existing
   export-to-folder action uses `/sdcard/OpenHC/` on Android 4.x when permitted.
5. Look for `USBALT test1 API=17`, the idle/active interface settings, and
   `ioctl USBDEVFS_SETINTERFACE ... result=0 errno=0`. A fallback warning means
   the native fix was NOT used. A negative result needs its errno investigated.
6. If projection works, test audio, touch, stop/start, unplug/replug at least
   three times, and a head-unit reboot. Note any freezes or missing audio.

If the phone reports a stale pairing or trust mismatch, remove only this test
connection's pairing record and pair again. Do not factory-reset either device.
To revert, stop and uninstall OpenHC USB Test and use the original application.

## Rebuild

Use JDK 17, SDK platform 36, build tools 35.0.0, NDK 23.2.8568313, Gradle 8.13.
Configure `ANDROID_HOME`, `JAVA_HOME`, and `GRADLE_USER_HOME` locally.
Put your existing authorized `openhc-identity.json` alone in a private directory
and set `OPENHC_IDENTITY_DIR` to it. Do not commit that file.

For a signed release, set `OPENHC_SIGNING` to a private properties file containing
`storeFile`, `storePassword`, `keyAlias`, and `keyPassword`. This local test uses
its own persistent signing key under `.private/signing/`; do not distribute it.
Neither that key nor private identity data belongs in the source patch.

```powershell
.\gradlew.bat --no-daemon --max-workers=2 :app:assembleRelease :platform:testDebugUnitTest :app:testDebugUnitTest :core:session:test :core:session:animalsnifferMain
```

Computer-side tests do not emulate the Honda USB kernel or prove successful
on-vehicle operation. Confirm the actual API 17 device using exported logs.
