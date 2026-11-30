# PC Monitor LAN Share for Android

Standalone Android app for browsing/downloading files from the paired Windows PC Monitor and temporarily sharing a user-selected Android folder to Windows.

- Android 11+ (minSdk 30), API 36 build.
- Select a folder using the Android system folder picker.
- Phone sharing requires an explicit confirmation and a 5-minute, 10-minute, or unlimited duration.
- Read-only file browsing and downloads; no remote write/delete operations.
- Pairing uses the 6-digit code displayed on the device being shared.
- TCP 8767 for Android sharing, UDP 8766 for discovery.

Build with JDK 17, Gradle 8.11.1, Android SDK 36:

```bash
gradle -p android-lan-share :app:assembleDebug
```
